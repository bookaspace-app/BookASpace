package app.bookaspace.importer

import app.bookaspace.accounts.Account
import app.bookaspace.audit.AuditEntry
import app.bookaspace.bookings.Booking
import app.bookaspace.bookings.BookingCalendarEvent
import app.bookaspace.bookings.TITLE_LENGTH
import app.bookaspace.data.Repositories
import app.bookaspace.data.isDuplicate
import app.bookaspace.facilities.Facility
import app.bookaspace.json.AppJson
import kotlinx.serialization.json.encodeToJsonElement
import app.bookaspace.legacy.LoginCode
import app.bookaspace.legacy.RosterEntry
import app.bookaspace.members.Invite
import app.bookaspace.members.Member
import app.bookaspace.members.MemberClaimToken
import app.bookaspace.members.MemberRole
import app.bookaspace.members.MemberStatus
import app.bookaspace.members.NotificationScope
import app.bookaspace.outbox.BookingChange
import app.bookaspace.outbox.CalendarBookingPayload
import app.bookaspace.outbox.CalendarOutbox
import app.bookaspace.outbox.OutboxMessage
import app.bookaspace.outbox.OutboxStatus
import app.bookaspace.outbox.TelegramBookingPayload
import app.bookaspace.telegram.TelegramLink
import app.bookaspace.telegram.TelegramLinkToken
import app.bookaspace.tenants.CalendarConnection
import app.bookaspace.tenants.CalendarConnectionStatus
import app.bookaspace.tenants.Team
import app.bookaspace.tenants.Tenant
import app.bookaspace.tenants.TenantStatus
import java.sql.SQLException
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlin.time.measureTimedValue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The IDs of one kind of row in the old database: all of them, and those that are in the new database once it has been imported (or would be, in a dry run). */
private class Ids(val name: String) {
    val seen = hashSetOf<UUID>()
    val ok = hashSetOf<UUID>()
}

/** Copies the old database into the new one, in the order that rows can refer to each other, through the repositories of the API. */
class Importer(
    private val old: OldDatabase,
    private val repos: Repositories,
    private val dryRun: Boolean,
    private val progress: (String) -> Unit,
    private val chunkSize: Int = CHUNK_SIZE,
) {
    private val report = ImportReport()
    private val started = TimeSource.Monotonic.markNow()

    private val accountIds = Ids("account")
    private val tenantIds = Ids("organisation")
    private val teamIds = Ids("unit")
    private val memberIds = Ids("member")
    private val facilityIds = Ids("facility")
    private val bookingIds = Ids("booking")

    private val accountCreatedAt = hashMapOf<UUID, Instant>()
    private val tenantCreatedAt = hashMapOf<UUID, Instant>()

    suspend fun run(): ImportReport {
        if (!old.serverEnforcesReadOnly) {
            report.info("The old database cannot be put in a read-only transaction (TiDB cannot). The importer only sends SELECT, and the login should only be able to read.")
        }
        accounts()
        tenants()
        teams()
        members()
        facilities()
        bookings()
        calendarConnections()
        calendarEvents()
        invites()
        claimTokens()
        telegramLinks()
        telegramLinkTokens()
        roster()
        loginCodes()
        outbox()
        audit()
        report.info("Columns that the new schema does not have are not carried over: the surrogate IDs of CalendarConnection, FacilityUnitAccess, LoginOtp and TelegramLink, and TenantId of BookingCalendarEvent and FacilityUnitAccess (it follows from the booking or the facility). They held no other information.")
        log("All tables done")
        return report
    }

    private suspend fun accounts() =
        transfer(
            Stage(
                "accounts", "Id", read("SELECT Id, ClerkUserId, Name, Email, CreatedAt, DeletedAt FROM `UserAccount`"), accountIds,
                map = { r ->
                    Account(r.id("Id"), r.text("ClerkUserId"), r.textOrNull("Name"), r.textOrNull("Email"), r.instant("CreatedAt"), r.instantOrNull("DeletedAt"))
                        .also { accountCreatedAt[it.id] = it.createdAt }
                },
                keyOf = { it.id },
                find = { repos.accounts.findAll(it) },
                insert = { repos.accounts.insertAll(it) },
                update = { repos.accounts.save(it) },
            )
        )

    private suspend fun tenants() =
        transfer(
            Stage(
                "tenants", "Id",
                read(
                    "SELECT Id, Slug, Name, TimeZone, DefaultCountryCode, SlotMinutes, Status, DeleteAfter, RequireApproval, LegacyClaimEnabled, CreatedByUserId, CreatedAt FROM `Tenant`"
                ),
                tenantIds,
                map = { r ->
                    val createdAt = r.instant("CreatedAt")
                    Tenant(
                        r.id("Id"), r.text("Slug"), r.text("Name"), r.text("TimeZone"), r.text("DefaultCountryCode"), r.int("SlotMinutes"),
                        enumOf(r, "Status", TENANT_STATUS), r.instantOrNull("DeleteAfter"), r.bool("RequireApproval"), r.bool("LegacyClaimEnabled"),
                        optionalParent(accountIds, r.idOrNull("CreatedByUserId"), "Tenant.CreatedByUserId", r.text("Id")), createdAt, createdAt,
                    ).also { tenantCreatedAt[it.id] = createdAt }
                },
                keyOf = { it.id },
                find = { repos.tenants.findAll(it) },
                insert = { repos.tenants.insertAll(it) },
                update = { repos.tenants.save(it) },
            )
        )

    /** A team has no creation time in the old database: its organisation's is used, so it is the same on every run. */
    private suspend fun teams() =
        transfer(
            Stage(
                "teams", "Id", read("SELECT Id, TenantId, Name FROM `Unit`"), teamIds,
                map = { r ->
                    val tenantId = parent(tenantIds, r.id("TenantId"))
                    Team(r.id("Id"), tenantId, r.text("Name"), tenantCreatedAt.getValue(tenantId))
                },
                keyOf = { it.id },
                find = { repos.tenants.findTeams(it) },
                insert = { repos.tenants.insertTeams(it) },
                update = { repos.tenants.saveTeam(it) },
            )
        )

    private suspend fun members() =
        transfer(
            Stage(
                "members", "Id",
                read("SELECT Id, TenantId, UserId, DisplayName, Phone, UnitId, Role, NotificationScope, Status, LegacyChatId, CreatedAt FROM `TenantMember`"),
                memberIds,
                map = { r ->
                    val id = r.id("Id")
                    val createdAt = r.instant("CreatedAt")
                    Member(
                        id, parent(tenantIds, r.id("TenantId")), optionalParent(accountIds, r.idOrNull("UserId"), "TenantMember.UserId", id.toString()), r.text("DisplayName"),
                        r.textOrNull("Phone"), optionalParent(teamIds, r.idOrNull("UnitId"), "TenantMember.UnitId", id.toString()), enumOf(r, "Role", MEMBER_ROLE),
                        enumOf(r, "NotificationScope", NOTIFICATION_SCOPE), enumOf(r, "Status", MEMBER_STATUS), r.textOrNull("LegacyChatId"), createdAt, createdAt,
                    )
                },
                keyOf = { it.id },
                find = { repos.members.findAll(it) },
                insert = { repos.members.insertAll(it) },
                update = { repos.members.save(it) },
            )
        )

    /** A facility has no creation time in the old database either. Its teams come from FacilityUnitAccess, and are counted as `facility_teams`. */
    private suspend fun facilities() {
        val access = read("SELECT FacilityId, UnitId FROM `FacilityUnitAccess`")
        report.fetched("facility_teams", access.size)
        val facilityRows = read("SELECT Id, TenantId, Name, `Group`, AvailableToAll FROM `Facility`")
        val facilityKeys = facilityRows.mapNotNull { r -> runCatching { r.id("Id") }.getOrNull() }.toSet()
        val teamsOfFacility = hashMapOf<UUID, MutableSet<UUID>>()
        for (row in access) {
            val facility = runCatching { row.id("FacilityId") }.getOrNull()
            val team = runCatching { row.id("UnitId") }.getOrNull()
            val reason =
                when {
                    facility == null || team == null -> "FacilityId or UnitId is not an ID"
                    facility !in facilityKeys -> "its facility $facility is not in the old database"
                    team !in teamIds.ok -> if (team in teamIds.seen) "its unit $team was not imported" else "its unit $team is not in the old database"
                    else -> null
                }
            if (reason != null) report.fail("facility_teams", "$facility/$team", reason) else teamsOfFacility.getOrPut(facility!!) { linkedSetOf() } += team!!
        }

        transfer(
            Stage(
                "facilities", "Id", facilityRows, facilityIds,
                map = { r ->
                    val id = r.id("Id")
                    val tenantId = parent(tenantIds, r.id("TenantId"))
                    val createdAt = tenantCreatedAt.getValue(tenantId)
                    Facility(id, tenantId, r.text("Name"), r.textOrNull("Group"), r.bool("AvailableToAll"), teamsOfFacility[id].orEmpty(), createdAt, createdAt)
                },
                keyOf = { it.id },
                find = { repos.facilities.findAll(it) },
                insert = { repos.facilities.insertAll(it) },
                update = { repos.facilities.save(it) },
                onOutcome = { facility, existing, outcome ->
                    for (team in facility.teamIds) {
                        report.record("facility_teams", if (outcome == Outcome.Skipped || (existing != null && team in existing.teamIds)) Outcome.Skipped else Outcome.Created)
                    }
                },
            )
        )
        for ((facility, teams) in teamsOfFacility.filterKeys { it !in facilityIds.ok }) {
            teams.forEach { report.fail("facility_teams", "$facility/$it", "its facility $facility was not imported") }
        }
    }

    private suspend fun bookings() =
        transfer(
            Stage(
                "bookings", "Id",
                read(
                    "SELECT Id, TenantId, FacilityId, StartUtc, EndUtc, Conduct, Description, PocName, PocPhone, BookedByMemberId, UpdatedByMemberId, UnitId, BatchId, Revision, " +
                        "CreatedAt, UpdatedAt, CancelledAt, CancelledByMemberId FROM `Booking`"
                ),
                bookingIds,
                map = { r ->
                    val id = r.id("Id")
                    Booking(
                        id, parent(tenantIds, r.id("TenantId")), parent(facilityIds, r.id("FacilityId")), r.instant("StartUtc"), r.instant("EndUtc"), title(r.text("Conduct"), id),
                        r.textOrNull("Description"), r.textOrNull("PocName"), r.textOrNull("PocPhone"), parent(memberIds, r.id("BookedByMemberId")),
                        optionalParent(memberIds, r.idOrNull("UpdatedByMemberId"), "Booking.UpdatedByMemberId", id.toString()),
                        optionalParent(memberIds, r.idOrNull("CancelledByMemberId"), "Booking.CancelledByMemberId", id.toString()),
                        optionalParent(teamIds, r.idOrNull("UnitId"), "Booking.UnitId", id.toString()), r.idOrNull("BatchId"), r.int("Revision"), r.instant("CreatedAt"),
                        r.instant("UpdatedAt"), r.instantOrNull("CancelledAt"),
                    )
                },
                keyOf = { it.id },
                find = { repos.bookings.findAll(it) },
                insert = { repos.bookings.insertAll(it) },
                update = { repos.bookings.save(it) },
            )
        )

    /** The old system allowed longer titles than the new one holds: they are cut, without splitting a character, and reported. */
    private fun title(text: String, id: UUID): String {
        if (text.length <= TITLE_LENGTH) return text
        report.note("Booking titles longer than $TITLE_LENGTH characters were cut", id.toString())
        val end = if (text[TITLE_LENGTH - 1].isHighSurrogate()) TITLE_LENGTH - 1 else TITLE_LENGTH
        return text.substring(0, end)
    }

    private suspend fun calendarConnections() =
        transfer(
            Stage(
                "calendar_connections", "TenantId",
                read("SELECT TenantId, CalendarId, Status, LastError, VerificationCodeHash, VerificationExpiresAt, CreatedAt FROM `CalendarConnection`"), null,
                map = { r ->
                    CalendarConnection(
                        parent(tenantIds, r.id("TenantId")), r.text("CalendarId"), enumOf(r, "Status", CALENDAR_STATUS), r.textOrNull("LastError"),
                        r.textOrNull("VerificationCodeHash"), r.instantOrNull("VerificationExpiresAt"), r.instant("CreatedAt"),
                    )
                },
                keyOf = { it.tenantId },
                find = { repos.tenants.calendarConnections(it) },
                insert = { repos.tenants.insertCalendarConnections(it) },
                update = { repos.tenants.saveCalendarConnection(it) },
            )
        )

    private suspend fun calendarEvents() =
        transfer(
            Stage(
                "booking_calendar_events", "BookingId", read("SELECT BookingId, CalendarId, EventId, SyncedRevision, SyncedAt FROM `BookingCalendarEvent`"), null,
                map = { r ->
                    BookingCalendarEvent(parent(bookingIds, r.id("BookingId")), r.text("CalendarId"), r.text("EventId"), r.int("SyncedRevision"), r.instant("SyncedAt"))
                },
                keyOf = { it.bookingId },
                find = { repos.bookings.calendarEvents(it) },
                insert = { repos.bookings.insertCalendarEvents(it) },
                update = { repos.bookings.saveCalendarEvent(it) },
            )
        )

    private suspend fun invites() =
        transfer(
            Stage(
                "invites", "Id",
                read("SELECT Id, TenantId, TokenHash, Role, UnitId, ExpiresAt, MaxUses, Uses, RevokedAt, CreatedByMemberId, CreatedAt FROM `TenantInvite`"), null,
                map = { r ->
                    val id = r.id("Id")
                    Invite(
                        id, parent(tenantIds, r.id("TenantId")), r.text("TokenHash"), enumOf(r, "Role", MEMBER_ROLE),
                        optionalParent(teamIds, r.idOrNull("UnitId"), "TenantInvite.UnitId", id.toString()), r.instant("ExpiresAt"), r.int("MaxUses"), r.int("Uses"),
                        r.instantOrNull("RevokedAt"), optionalParent(memberIds, r.idOrNull("CreatedByMemberId"), "TenantInvite.CreatedByMemberId", id.toString()),
                        r.instant("CreatedAt"),
                    )
                },
                keyOf = { it.id },
                find = { repos.members.findInvites(it) },
                insert = { repos.members.insertInvites(it) },
                update = { repos.members.saveInvite(it) },
            )
        )

    private suspend fun claimTokens() =
        transfer(
            Stage(
                "member_claim_tokens", "Id", read("SELECT Id, UserId, TenantId, TokenHash, ExpiresAt, UsedAt FROM `MemberClaimToken`"), null,
                map = { r ->
                    MemberClaimToken(
                        r.id("Id"), parent(accountIds, r.id("UserId")), parent(tenantIds, r.id("TenantId")), r.text("TokenHash"), r.instant("ExpiresAt"), r.instantOrNull("UsedAt"),
                    )
                },
                keyOf = { it.id },
                find = { repos.members.findClaimTokens(it) },
                insert = { repos.members.insertClaimTokens(it) },
                update = { repos.members.saveClaimToken(it) },
            )
        )

    /** A TelegramLink row that has a chat is a link. One that has neither a chat nor a token has nothing to carry over. */
    private suspend fun telegramLinks() {
        val empty = read("SELECT UserId FROM `TelegramLink` WHERE ChatId IS NULL AND TokenHash IS NULL")
        empty.forEach { report.note("TelegramLink rows with neither a chat nor a token, not carried over", it.text("UserId")) }
        transfer(
            Stage(
                "telegram_links", "UserId", read("SELECT UserId, ChatId, LinkedAt FROM `TelegramLink` WHERE ChatId IS NOT NULL"), null,
                map = { r ->
                    val account = parent(accountIds, r.id("UserId"))
                    val linkedAt = r.instantOrNull("LinkedAt")
                    if (linkedAt == null) report.note("TelegramLink.LinkedAt is empty, the time the account was made is used", account.toString())
                    TelegramLink(account, r.text("ChatId"), linkedAt ?: accountCreatedAt.getValue(account))
                },
                keyOf = { it.accountId },
                find = { repos.telegram.findByAccounts(it) },
                insert = { repos.telegram.insertAll(it) },
                update = { repos.telegram.save(it) },
            )
        )
    }

    /** A pending token is kept even when it has expired: the API ignores it, and replaces it with the next one the person asks for. */
    private suspend fun telegramLinkTokens() =
        transfer(
            Stage(
                "telegram_link_tokens", "UserId",
                read("SELECT UserId, TokenHash, TokenExpiresAt FROM `TelegramLink` WHERE TokenHash IS NOT NULL"), null,
                map = { r -> TelegramLinkToken(parent(accountIds, r.id("UserId")), r.text("TokenHash"), r.instant("TokenExpiresAt")) },
                keyOf = { it.accountId },
                find = { repos.telegram.findTokensByAccounts(it) },
                insert = { repos.telegram.insertTokens(it) },
                update = { repos.telegram.saveToken(it) },
            )
        )

    private suspend fun roster() =
        transfer(
            Stage(
                "roster_entries", "Id", read("SELECT Id, TenantId, Name, Unit, Phone FROM `RosterEntry`"), null,
                map = { r -> RosterEntry(r.id("Id"), parent(tenantIds, r.id("TenantId")), r.text("Name"), r.textOrNull("Unit"), r.text("Phone")) },
                keyOf = { it.id },
                find = { repos.phoneSignIn.findRosterEntries(it) },
                insert = { repos.phoneSignIn.insertRosterEntries(it) },
                update = { repos.phoneSignIn.saveRosterEntry(it) },
            )
        )

    /** One code for each phone, the newest. The codes last minutes, so they are only carried over so that a person who asked for one just before the switch can still use it. */
    private suspend fun loginCodes() {
        val all = read("SELECT Phone, CodeHash, CreatedAt FROM `LoginOtp`")
        val newest = all.groupBy { it.text("Phone") }.mapValues { (_, rows) -> rows.maxBy { it.instant("CreatedAt") } }
        val superseded = all.filter { newest.getValue(it.text("Phone")) !== it }
        superseded.forEach { report.note("LoginOtp rows that a newer code for the same phone replaced, not carried over", it.text("Phone")) }
        report.fetched("login_codes", superseded.size)
        repeat(superseded.size) { report.record("login_codes", Outcome.Skipped) }
        transfer(
            Stage(
                "login_codes", "Phone", newest.values.toList(), null,
                map = { r -> LoginCode(r.text("Phone"), r.text("CodeHash"), r.instant("CreatedAt")) },
                keyOf = { it.phone },
                find = { repos.phoneSignIn.findLoginCodes(it) },
                insert = { repos.phoneSignIn.insertLoginCodes(it) },
                update = { repos.phoneSignIn.saveLoginCode(it) },
            )
        )
    }

    /**
     * Messages that are not done are carried over, with their payload in the new shape, to be sent by the new system. Messages that are done, given up on or
     * skipped are history: they are not carried over, but one that was carried over while it was pending and has been done since is brought up to date,
     * so that a later run does not leave it to be sent twice. A lease held by the old system is dropped.
     */
    private suspend fun outbox() {
        for (row in read("SELECT Status, COUNT(*) AS Total FROM `OutboxMessage` WHERE Status <> 1 GROUP BY Status")) {
            val name = OUTBOX_STATUS[row.int("Status")] ?: "unknown"
            report.info("${row.int("Total")} OutboxMessage rows are $name: history, carried over only if an earlier run carried them over while they were pending")
        }
        transfer(
            Stage(
                "outbox_messages", "Id",
                read(
                    "SELECT Id, TenantId, Type, Payload, Status, Attempts, NextAttemptAt, CreatedAt, CompletedAt, LastError FROM `OutboxMessage`"
                ),
                null,
                map = { r ->
                    val id = r.id("Id")
                    val type = r.text("Type")
                    OutboxMessage(
                        id, parent(tenantIds, r.id("TenantId")), type, outboxPayload(type, r.text("Payload"), id.toString()), enumOf(r, "Status", OUTBOX_STATUS),
                        r.int("Attempts"), r.instant("NextAttemptAt"), null, null, r.instant("CreatedAt"), r.instantOrNull("CompletedAt"), r.textOrNull("LastError"),
                    )
                },
                keyOf = { it.id },
                find = { repos.outbox.findAll(it) },
                insert = { repos.outbox.insertAll(it) },
                update = { repos.outbox.save(it) },
                createIf = { it.status == OutboxStatus.Pending },
            )
        )
    }

    private suspend fun audit() =
        transfer(
            Stage(
                "audit_entries", "Id", read("SELECT Id, TenantId, ActorMemberId, Action, TargetType, TargetId, Summary, At FROM `AuditEntry`"), null,
                map = { r ->
                    val id = r.id("Id")
                    val target = r.textOrNull("TargetId")?.let { text ->
                        runCatching { UUID.fromString(text) }.getOrElse {
                            report.note("AuditEntry.TargetId is not an ID, set to none", id.toString())
                            null
                        }
                    }
                    AuditEntry(
                        id, parent(tenantIds, r.id("TenantId")), optionalParent(memberIds, r.idOrNull("ActorMemberId"), "AuditEntry.ActorMemberId", id.toString()), r.text("Action"),
                        r.textOrNull("TargetType"), target, r.text("Summary"), r.instant("At"),
                    )
                },
                keyOf = { it.id },
                find = { repos.audit.findAll(it) },
                insert = { repos.audit.insertAll(it) },
                update = { repos.audit.save(it) },
            )
        )

    // The payloads are written as the handlers of the new system read them: made with the classes the handlers use, from the old property names

    private fun outboxPayload(type: String, text: String, key: String): JsonElement {
        val old = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrElse { throw Rejected("the payload is not a JSON object") }
        return when (type) {
            TelegramBookingPayload.TYPE ->
                encoded(
                    TelegramBookingPayload(
                        change = old.field("Change").let { value ->
                            if (value.isString) BookingChange.valueOf(value.content) else BookingChange.entries[value.content.toInt()]
                        },
                        bookingIds = old.list("BookingIds"),
                        actorMemberId = UUID.fromString(old.field("ActorMemberId").content),
                        previousStartUtc = old.fieldOrNull("PreviousStartUtc")?.let { instantOf(it.content) },
                        previousEndUtc = old.fieldOrNull("PreviousEndUtc")?.let { instantOf(it.content) },
                        delivered = old.list("Delivered"),
                    )
                )
            CalendarOutbox.MESSAGE_TYPE -> encoded(CalendarBookingPayload(UUID.fromString(old.field("BookingId").content), old.fieldOrNull("Force")?.boolean ?: false))
            else -> {
                report.note("OutboxMessage of a type that this importer does not know, the payload is kept as it was", key)
                old
            }
        }
    }

    private inline fun <reified T> encoded(payload: T): JsonElement = AppJson.encodeToJsonElement(payload)

    /** The property as the old system named it (`BookingIds`), or with a lower-case first letter. */
    private fun JsonObject.property(name: String): JsonElement? = (this[name] ?: this[name.replaceFirstChar { it.lowercase() }])?.takeIf { it !is JsonNull }

    private fun JsonObject.fieldOrNull(name: String): JsonPrimitive? = property(name)?.jsonPrimitive

    private fun JsonObject.field(name: String): JsonPrimitive = fieldOrNull(name) ?: throw Rejected("the payload has no $name")

    private fun JsonObject.list(name: String): List<UUID> = property(name)?.jsonArray?.map { UUID.fromString(it.jsonPrimitive.content) } ?: emptyList()

    private fun instantOf(text: String): Instant =
        runCatching { OffsetDateTime.parse(text).toInstant() }.getOrElse { LocalDateTime.parse(text).toInstant(ZoneOffset.UTC) }

    // Parents: a row whose required parent is not there fails, and one whose optional parent is not there loses the reference

    private fun parent(ids: Ids, id: UUID): UUID {
        if (id in ids.ok) return id
        throw Rejected(if (id in ids.seen) "its ${ids.name} $id was not imported" else "its ${ids.name} $id is not in the old database")
    }

    private fun optionalParent(ids: Ids, id: UUID?, column: String, key: String): UUID? {
        if (id == null || id in ids.ok) return id
        report.note("$column: its ${ids.name} ${if (id in ids.seen) "was not imported" else "is not in the old database"}, set to none", key)
        return null
    }

    private fun <E> enumOf(row: SourceRow, column: String, values: Map<Int, E>): E =
        row.int(column).let { value -> values[value] ?: throw Rejected("$column has the value $value, which the old system did not use") }

    /** Every row [select] gives in the old database, with a line before and after, as a big table takes a while. */
    private fun read(select: String): List<SourceRow> {
        val table = select.substringAfter(" FROM `").substringBefore("`")
        log("Reading $table from the old database")
        val (rows, took) = measureTimedValue { old.rows(select) }
        log("  read ${rows.size} rows of $table in ${took.text()}")
        return rows
    }

    /** A line of progress, with how long the run has been going. It never has the values of a row in it, nor its key, which for a login code is a phone number. */
    private fun log(text: String) = progress("[${"%7.1f".format(Locale.ROOT, started.elapsedNow().inWholeMilliseconds / 1000.0)}s] $text")

    private fun Duration.text(): String = toString(if (this < 1.seconds) DurationUnit.MILLISECONDS else DurationUnit.SECONDS, if (this < 1.seconds) 0 else 1)

    // The transfer of one entity: in chunks, each looked up with one query and written in one transaction, the new rows sent together. A chunk that fails is
    // tried again in halves. What a row costs is then mostly the work of the database, and not the way to it and back

    private class Stage<K : Any, T : Any>(
        val entity: String,
        val keyColumn: String,
        val rows: List<SourceRow>,
        /** Where the IDs are remembered, if other rows refer to these. */
        val ids: Ids?,
        val map: (SourceRow) -> T,
        /** What the row is found by in the new database. A UUID if there are [ids]. */
        val keyOf: (T) -> K,
        val find: suspend (List<K>) -> List<T>,
        val insert: suspend (List<T>) -> Unit,
        val update: suspend (T) -> Unit,
        /** Whether a row that is not in the new database is added. Those that are there are always brought up to date. */
        val createIf: (T) -> Boolean = { true },
        val onOutcome: (T, T?, Outcome) -> Unit = { _, _, _ -> },
    )

    private class Planned<T>(val key: String, val value: T, val existing: T?)

    private suspend fun <K : Any, T : Any> transfer(stage: Stage<K, T>) {
        val total = stage.rows.size
        val counts = report[stage.entity]
        report.fetched(stage.entity, total)
        log("${stage.entity}: $total rows to import")
        stage.ids?.let { ids -> stage.rows.forEach { row -> runCatching { row.id(stage.keyColumn) }.getOrNull()?.let { ids.seen += it } } }
        val before = counts.copy()
        val stageStarted = TimeSource.Monotonic.markNow()
        var done = 0

        for (chunk in stage.rows.chunked(chunkSize)) {
            val chunkBefore = counts.copy()
            val mapped = chunk.mapNotNull { row ->
                try {
                    (row.textOrNull(stage.keyColumn) ?: "?") to stage.map(row)
                } catch (e: Rejected) {
                    report.fail(stage.entity, row.textOrNull(stage.keyColumn) ?: "?", e.reason)
                    null
                }
            }
            val (existing, lookup) = measureTimedValue { if (mapped.isEmpty()) emptyMap() else stage.find(mapped.map { (_, value) -> stage.keyOf(value) }).associateBy(stage.keyOf) }
            val toWrite = mutableListOf<Planned<T>>()
            for ((key, value) in mapped) {
                val found = existing[stage.keyOf(value)]
                when {
                    found == value -> finish(stage, value, found, Outcome.Skipped)
                    found == null && !stage.createIf(value) -> finish(stage, value, found, Outcome.Skipped, remember = false)
                    else -> toWrite += Planned(key, value, found)
                }
            }
            val write = measureTime {
                if (dryRun) toWrite.forEach { finish(stage, it.value, it.existing, if (it.existing == null) Outcome.Created else Outcome.Updated) } else write(stage, toWrite)
            }
            done += chunk.size
            log("  ${stage.entity}: $done of $total (${done * 100L / total}%), ${counts.since(chunkBefore)}; looked up in ${lookup.text()}" + if (dryRun) "" else ", written in ${write.text()}")
        }

        log("  ${stage.entity} done in ${stageStarted.elapsedNow().text()}: ${counts.since(before)}")
    }

    private suspend fun <K : Any, T : Any> write(stage: Stage<K, T>, planned: List<Planned<T>>, isRetry: Boolean = false) {
        if (planned.isEmpty()) return
        try {
            repos.db.transaction {
                val (new, changed) = planned.partition { it.existing == null }
                // The changes first: one can give up a name or a number that a new row has now
                changed.forEach { stage.update(it.value) }
                if (new.isNotEmpty()) stage.insert(new.map { it.value })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isRowProblem(e)) throw e
            if (planned.size == 1) {
                val one = planned.single()
                val reason = describe(e)
                log("  ${stage.entity}: found a row that was refused: $reason. The report at the end says which")
                report.fail(stage.entity, one.key, reason)
            } else {
                if (!isRetry) log("  ${stage.entity}: a row in this chunk was refused (${describe(e)}). Trying the ${planned.size} rows again in halves, to find it")
                val half = planned.size / 2
                write(stage, planned.subList(0, half), isRetry = true)
                write(stage, planned.subList(half, planned.size), isRetry = true)
            }
            return
        }
        planned.forEach { finish(stage, it.value, it.existing, if (it.existing == null) Outcome.Created else Outcome.Updated) }
    }

    private fun <K : Any, T : Any> finish(stage: Stage<K, T>, value: T, existing: T?, outcome: Outcome, remember: Boolean = true) {
        report.record(stage.entity, outcome)
        if (remember) stage.ids?.let { it.ok += stage.keyOf(value) as UUID }
        stage.onOutcome(value, existing, outcome)
    }

    /** What the database refused one row for (not the database being gone, which stops the run). */
    private fun isRowProblem(e: Exception): Boolean =
        e.isDuplicate() || generateSequence<Throwable>(e) { it.cause }.any { it is IllegalArgumentException || (it is SQLException && it.sqlState?.let { s -> s.startsWith("22") || s.startsWith("23") } == true) }

    /** Why, without the values: a row has phone numbers and names in it, and the report is read by more people than the database. */
    private fun describe(e: Exception): String {
        val causes = generateSequence<Throwable>(e) { it.cause }.toList()
        causes.firstOrNull { it is IllegalArgumentException }?.let { return "a value does not fit its column in the new schema" }
        if (e.isDuplicate()) {
            val index = causes.firstNotNullOfOrNull { Regex("for key '([^']+)'").find(it.message ?: "")?.groupValues?.get(1) }
            return "a value that has to be unique is used by another row" + (index?.let { " ($it)" } ?: "")
        }
        val sql = causes.filterIsInstance<SQLException>().firstOrNull()
        val constraint = Regex("CONSTRAINT `([^`]+)`").find(sql?.message ?: "")?.groupValues?.get(1)
        return "the new database refused it (SQL state ${sql?.sqlState}, code ${sql?.errorCode}${constraint?.let { ", $it" } ?: ""})"
    }

    companion object {
        const val CHUNK_SIZE = 1000

        // The integers the old system stored, from its IntEnums (the commit before the schema was redesigned)
        private val TENANT_STATUS = mapOf(1 to TenantStatus.Active, 2 to TenantStatus.Suspended, 3 to TenantStatus.PendingDeletion)
        private val MEMBER_ROLE = mapOf(1 to MemberRole.Member, 2 to MemberRole.Admin)
        private val NOTIFICATION_SCOPE = mapOf(0 to NotificationScope.None, 1 to NotificationScope.Team, 2 to NotificationScope.All)
        private val MEMBER_STATUS = mapOf(1 to MemberStatus.Active, 2 to MemberStatus.Pending, 3 to MemberStatus.Unclaimed, 4 to MemberStatus.Removed)
        private val CALENDAR_STATUS =
            mapOf(1 to CalendarConnectionStatus.Active, 2 to CalendarConnectionStatus.Failed, 3 to CalendarConnectionStatus.Disabled, 4 to CalendarConnectionStatus.Pending)
        private val OUTBOX_STATUS = mapOf(1 to OutboxStatus.Pending, 2 to OutboxStatus.Done, 3 to OutboxStatus.Dead, 4 to OutboxStatus.Skipped)
    }
}

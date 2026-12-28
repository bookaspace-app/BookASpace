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
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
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
        return report
    }

    private suspend fun accounts() =
        transfer(
            Stage(
                "accounts", "Id", old.rows("SELECT Id, ClerkUserId, Name, Email, CreatedAt, DeletedAt FROM `UserAccount`"), Tracked(accountIds) { it.id },
                map = { r ->
                    Account(r.id("Id"), r.text("ClerkUserId"), r.textOrNull("Name"), r.textOrNull("Email"), r.instant("CreatedAt"), r.instantOrNull("DeletedAt"))
                        .also { accountCreatedAt[it.id] = it.createdAt }
                },
                find = { repos.accounts.find(it.id) },
                save = { repos.accounts.save(it) },
            )
        )

    private suspend fun tenants() =
        transfer(
            Stage(
                "tenants", "Id",
                old.rows(
                    "SELECT Id, Slug, Name, TimeZone, DefaultCountryCode, SlotMinutes, Status, DeleteAfter, RequireApproval, LegacyClaimEnabled, CreatedByUserId, CreatedAt FROM `Tenant`"
                ),
                Tracked(tenantIds) { it.id },
                map = { r ->
                    val createdAt = r.instant("CreatedAt")
                    Tenant(
                        r.id("Id"), r.text("Slug"), r.text("Name"), r.text("TimeZone"), r.text("DefaultCountryCode"), r.int("SlotMinutes"),
                        enumOf(r, "Status", TENANT_STATUS), r.instantOrNull("DeleteAfter"), r.bool("RequireApproval"), r.bool("LegacyClaimEnabled"),
                        optionalParent(accountIds, r.idOrNull("CreatedByUserId"), "Tenant.CreatedByUserId", r.text("Id")), createdAt, createdAt,
                    ).also { tenantCreatedAt[it.id] = createdAt }
                },
                find = { repos.tenants.find(it.id) },
                save = { repos.tenants.save(it) },
            )
        )

    /** A team has no creation time in the old database: its organisation's is used, so it is the same on every run. */
    private suspend fun teams() =
        transfer(
            Stage(
                "teams", "Id", old.rows("SELECT Id, TenantId, Name FROM `Unit`"), Tracked(teamIds) { it.id },
                map = { r ->
                    val tenantId = parent(tenantIds, r.id("TenantId"))
                    Team(r.id("Id"), tenantId, r.text("Name"), tenantCreatedAt.getValue(tenantId))
                },
                find = { repos.tenants.findTeam(it.tenantId, it.id) },
                save = { repos.tenants.saveTeam(it) },
            )
        )

    private suspend fun members() =
        transfer(
            Stage(
                "members", "Id",
                old.rows("SELECT Id, TenantId, UserId, DisplayName, Phone, UnitId, Role, NotificationScope, Status, LegacyChatId, CreatedAt FROM `TenantMember`"),
                Tracked(memberIds) { it.id },
                map = { r ->
                    val id = r.id("Id")
                    val createdAt = r.instant("CreatedAt")
                    Member(
                        id, parent(tenantIds, r.id("TenantId")), optionalParent(accountIds, r.idOrNull("UserId"), "TenantMember.UserId", id.toString()), r.text("DisplayName"),
                        r.textOrNull("Phone"), optionalParent(teamIds, r.idOrNull("UnitId"), "TenantMember.UnitId", id.toString()), enumOf(r, "Role", MEMBER_ROLE),
                        enumOf(r, "NotificationScope", NOTIFICATION_SCOPE), enumOf(r, "Status", MEMBER_STATUS), r.textOrNull("LegacyChatId"), createdAt, createdAt,
                    )
                },
                find = { repos.members.find(it.tenantId, it.id) },
                save = { repos.members.save(it) },
            )
        )

    /** A facility has no creation time in the old database either. Its teams come from FacilityUnitAccess, and are counted as `facility_teams`. */
    private suspend fun facilities() {
        val access = old.rows("SELECT FacilityId, UnitId FROM `FacilityUnitAccess`")
        report.fetched("facility_teams", access.size)
        val facilityRows = old.rows("SELECT Id, TenantId, Name, `Group`, AvailableToAll FROM `Facility`")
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
                "facilities", "Id", facilityRows, Tracked(facilityIds) { it.id },
                map = { r ->
                    val id = r.id("Id")
                    val tenantId = parent(tenantIds, r.id("TenantId"))
                    val createdAt = tenantCreatedAt.getValue(tenantId)
                    Facility(id, tenantId, r.text("Name"), r.textOrNull("Group"), r.bool("AvailableToAll"), teamsOfFacility[id].orEmpty(), createdAt, createdAt)
                },
                find = { repos.facilities.find(it.tenantId, it.id) },
                save = { repos.facilities.save(it) },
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
                old.rows(
                    "SELECT Id, TenantId, FacilityId, StartUtc, EndUtc, Conduct, Description, PocName, PocPhone, BookedByMemberId, UpdatedByMemberId, UnitId, BatchId, Revision, " +
                        "CreatedAt, UpdatedAt, CancelledAt, CancelledByMemberId FROM `Booking`"
                ),
                Tracked(bookingIds) { it.id },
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
                find = { repos.bookings.find(it.tenantId, it.id) },
                save = { repos.bookings.save(it) },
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
                old.rows("SELECT TenantId, CalendarId, Status, LastError, VerificationCodeHash, VerificationExpiresAt, CreatedAt FROM `CalendarConnection`"), null,
                map = { r ->
                    CalendarConnection(
                        parent(tenantIds, r.id("TenantId")), r.text("CalendarId"), enumOf(r, "Status", CALENDAR_STATUS), r.textOrNull("LastError"),
                        r.textOrNull("VerificationCodeHash"), r.instantOrNull("VerificationExpiresAt"), r.instant("CreatedAt"),
                    )
                },
                find = { repos.tenants.calendarConnection(it.tenantId) },
                save = { repos.tenants.saveCalendarConnection(it) },
            )
        )

    private suspend fun calendarEvents() =
        transfer(
            Stage(
                "booking_calendar_events", "BookingId", old.rows("SELECT BookingId, CalendarId, EventId, SyncedRevision, SyncedAt FROM `BookingCalendarEvent`"), null,
                map = { r ->
                    BookingCalendarEvent(parent(bookingIds, r.id("BookingId")), r.text("CalendarId"), r.text("EventId"), r.int("SyncedRevision"), r.instant("SyncedAt"))
                },
                find = { repos.bookings.calendarEvent(it.bookingId) },
                save = { repos.bookings.saveCalendarEvent(it) },
            )
        )

    private suspend fun invites() =
        transfer(
            Stage(
                "invites", "Id",
                old.rows("SELECT Id, TenantId, TokenHash, Role, UnitId, ExpiresAt, MaxUses, Uses, RevokedAt, CreatedByMemberId, CreatedAt FROM `TenantInvite`"), null,
                map = { r ->
                    val id = r.id("Id")
                    Invite(
                        id, parent(tenantIds, r.id("TenantId")), r.text("TokenHash"), enumOf(r, "Role", MEMBER_ROLE),
                        optionalParent(teamIds, r.idOrNull("UnitId"), "TenantInvite.UnitId", id.toString()), r.instant("ExpiresAt"), r.int("MaxUses"), r.int("Uses"),
                        r.instantOrNull("RevokedAt"), optionalParent(memberIds, r.idOrNull("CreatedByMemberId"), "TenantInvite.CreatedByMemberId", id.toString()),
                        r.instant("CreatedAt"),
                    )
                },
                find = { repos.members.findInvite(it.tenantId, it.id) },
                save = { repos.members.saveInvite(it) },
            )
        )

    private suspend fun claimTokens() =
        transfer(
            Stage(
                "member_claim_tokens", "Id", old.rows("SELECT Id, UserId, TenantId, TokenHash, ExpiresAt, UsedAt FROM `MemberClaimToken`"), null,
                map = { r ->
                    MemberClaimToken(
                        r.id("Id"), parent(accountIds, r.id("UserId")), parent(tenantIds, r.id("TenantId")), r.text("TokenHash"), r.instant("ExpiresAt"), r.instantOrNull("UsedAt"),
                    )
                },
                find = { repos.members.findClaimToken(it.id) },
                save = { repos.members.saveClaimToken(it) },
            )
        )

    /** A TelegramLink row that has a chat is a link. One that has neither a chat nor a token has nothing to carry over. */
    private suspend fun telegramLinks() {
        val empty = old.rows("SELECT UserId FROM `TelegramLink` WHERE ChatId IS NULL AND TokenHash IS NULL")
        empty.forEach { report.note("TelegramLink rows with neither a chat nor a token, not carried over", it.text("UserId")) }
        transfer(
            Stage(
                "telegram_links", "UserId", old.rows("SELECT UserId, ChatId, LinkedAt FROM `TelegramLink` WHERE ChatId IS NOT NULL"), null,
                map = { r ->
                    val account = parent(accountIds, r.id("UserId"))
                    val linkedAt = r.instantOrNull("LinkedAt")
                    if (linkedAt == null) report.note("TelegramLink.LinkedAt is empty, the time the account was made is used", account.toString())
                    TelegramLink(account, r.text("ChatId"), linkedAt ?: accountCreatedAt.getValue(account))
                },
                find = { repos.telegram.findByAccount(it.accountId) },
                save = { repos.telegram.save(it) },
            )
        )
    }

    /** A pending token is kept even when it has expired: the API ignores it, and replaces it with the next one the person asks for. */
    private suspend fun telegramLinkTokens() =
        transfer(
            Stage(
                "telegram_link_tokens", "UserId",
                old.rows("SELECT UserId, TokenHash, TokenExpiresAt FROM `TelegramLink` WHERE TokenHash IS NOT NULL"), null,
                map = { r -> TelegramLinkToken(parent(accountIds, r.id("UserId")), r.text("TokenHash"), r.instant("TokenExpiresAt")) },
                find = { repos.telegram.findTokenByAccount(it.accountId) },
                save = { repos.telegram.saveToken(it) },
            )
        )

    private suspend fun roster() =
        transfer(
            Stage(
                "roster_entries", "Id", old.rows("SELECT Id, TenantId, Name, Unit, Phone FROM `RosterEntry`"), null,
                map = { r -> RosterEntry(r.id("Id"), parent(tenantIds, r.id("TenantId")), r.text("Name"), r.textOrNull("Unit"), r.text("Phone")) },
                find = { repos.phoneSignIn.findRosterEntry(it.id) },
                save = { repos.phoneSignIn.saveRosterEntry(it) },
            )
        )

    /** One code for each phone, the newest. The codes last minutes, so they are only carried over so that a person who asked for one just before the switch can still use it. */
    private suspend fun loginCodes() {
        val all = old.rows("SELECT Phone, CodeHash, CreatedAt FROM `LoginOtp`")
        val newest = all.groupBy { it.text("Phone") }.mapValues { (_, rows) -> rows.maxBy { it.instant("CreatedAt") } }
        val superseded = all.filter { newest.getValue(it.text("Phone")) !== it }
        superseded.forEach { report.note("LoginOtp rows that a newer code for the same phone replaced, not carried over", it.text("Phone")) }
        report.fetched("login_codes", superseded.size)
        repeat(superseded.size) { report.record("login_codes", Outcome.Skipped) }
        transfer(
            Stage(
                "login_codes", "Phone", newest.values.toList(), null,
                map = { r -> LoginCode(r.text("Phone"), r.text("CodeHash"), r.instant("CreatedAt")) },
                find = { repos.phoneSignIn.findLoginCode(it.phone) },
                save = { repos.phoneSignIn.saveLoginCode(it) },
            )
        )
    }

    /**
     * Messages that are not done are carried over, with their payload in the new shape, to be sent by the new system. Messages that are done, given up on or
     * skipped are history: they are not carried over, but one that was carried over while it was pending and has been done since is brought up to date,
     * so that a later run does not leave it to be sent twice. A lease held by the old system is dropped.
     */
    private suspend fun outbox() {
        for (row in old.rows("SELECT Status, COUNT(*) AS Total FROM `OutboxMessage` WHERE Status <> 1 GROUP BY Status")) {
            val name = OUTBOX_STATUS[row.int("Status")] ?: "unknown"
            report.info("${row.int("Total")} OutboxMessage rows are $name: history, carried over only if an earlier run carried them over while they were pending")
        }
        transfer(
            Stage(
                "outbox_messages", "Id",
                old.rows(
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
                find = { repos.outbox.find(it.id) },
                save = { repos.outbox.save(it) },
                createIf = { it.status == OutboxStatus.Pending },
            )
        )
    }

    private suspend fun audit() =
        transfer(
            Stage(
                "audit_entries", "Id", old.rows("SELECT Id, TenantId, ActorMemberId, Action, TargetType, TargetId, Summary, At FROM `AuditEntry`"), null,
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
                find = { repos.audit.find(it.id) },
                save = { repos.audit.save(it) },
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

    // The transfer of one entity: in chunks, each looked up once and written in one transaction, and a chunk that fails is tried again in halves

    private class Tracked<T>(val ids: Ids, val idOf: (T) -> UUID)

    private class Stage<T : Any>(
        val entity: String,
        val keyColumn: String,
        val rows: List<SourceRow>,
        val tracked: Tracked<T>?,
        val map: (SourceRow) -> T,
        val find: suspend (T) -> T?,
        val save: suspend (T) -> Unit,
        /** Whether a row that is not in the new database is added. Those that are there are always brought up to date. */
        val createIf: (T) -> Boolean = { true },
        val onOutcome: (T, T?, Outcome) -> Unit = { _, _, _ -> },
    )

    private class Planned<T>(val key: String, val value: T, val existing: T?)

    private suspend fun <T : Any> transfer(stage: Stage<T>) {
        report.fetched(stage.entity, stage.rows.size)
        progress("${stage.entity}: ${stage.rows.size}")
        stage.tracked?.let { tracked -> stage.rows.forEach { row -> runCatching { row.id(stage.keyColumn) }.getOrNull()?.let { tracked.ids.seen += it } } }
        val before = report[stage.entity].let { listOf(it.created, it.updated, it.skipped, it.failed) }

        for (chunk in stage.rows.chunked(chunkSize)) {
            val mapped = chunk.mapNotNull { row ->
                try {
                    (row.textOrNull(stage.keyColumn) ?: "?") to stage.map(row)
                } catch (e: Rejected) {
                    report.fail(stage.entity, row.textOrNull(stage.keyColumn) ?: "?", e.reason)
                    null
                }
            }
            val existing = repos.db.transaction { mapped.map { (_, value) -> stage.find(value) } }
            val toWrite = mutableListOf<Planned<T>>()
            for ((index, pair) in mapped.withIndex()) {
                val (key, value) = pair
                val found = existing[index]
                when {
                    found == value -> finish(stage, value, found, Outcome.Skipped)
                    found == null && !stage.createIf(value) -> finish(stage, value, found, Outcome.Skipped, remember = false)
                    else -> toWrite += Planned(key, value, found)
                }
            }
            if (dryRun) toWrite.forEach { finish(stage, it.value, it.existing, if (it.existing == null) Outcome.Created else Outcome.Updated) } else write(stage, toWrite)
        }

        val c = report[stage.entity]
        progress("  ${stage.entity}: ${c.created - before[0]} created, ${c.updated - before[1]} updated, ${c.skipped - before[2]} skipped, ${c.failed - before[3]} failed")
    }

    private suspend fun <T : Any> write(stage: Stage<T>, planned: List<Planned<T>>) {
        if (planned.isEmpty()) return
        try {
            repos.db.transaction { planned.forEach { stage.save(it.value) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isRowProblem(e)) throw e
            if (planned.size == 1) {
                val one = planned.single()
                report.fail(stage.entity, one.key, describe(e))
            } else {
                val half = planned.size / 2
                write(stage, planned.subList(0, half))
                write(stage, planned.subList(half, planned.size))
            }
            return
        }
        planned.forEach { finish(stage, it.value, it.existing, if (it.existing == null) Outcome.Created else Outcome.Updated) }
    }

    private fun <T : Any> finish(stage: Stage<T>, value: T, existing: T?, outcome: Outcome, remember: Boolean = true) {
        report.record(stage.entity, outcome)
        if (remember) stage.tracked?.let { it.ids.ok += it.idOf(value) }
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

package app.bookaspace.fbs.data.legacy

import app.bookaspace.fbs.data.IntEnum
import app.bookaspace.fbs.data.entities.*
import java.time.Instant
import java.util.UUID

object AuditEntries : Table<AuditEntry>("AuditEntry") {
    val id = uuid("Id", AuditEntry::id).primaryKey()
    val tenantId = uuid("TenantId", AuditEntry::tenantId)
    val actorMemberId = uuidOrNull("ActorMemberId", AuditEntry::actorMemberId)
    val action = string("Action", 64, AuditEntry::action)
    val targetType = stringOrNull("TargetType", 32, AuditEntry::targetType)
    val targetId = uuidOrNull("TargetId", AuditEntry::targetId)
    val summary = string("Summary", 500, AuditEntry::summary)
    val at = instant("At", microseconds = true, AuditEntry::at)

    init {
        index("IX_AuditEntry_TenantId_At", tenantId.asc(), at.desc())
    }

    override fun read(row: Row) =
        AuditEntry(
            id = row[id],
            tenantId = row[tenantId],
            actorMemberId = row[actorMemberId],
            action = row[action],
            targetType = row[targetType],
            targetId = row[targetId],
            summary = row[summary],
            at = row[at],
        )
}

object Bookings : Table<Booking>("Booking") {
    val id = uuid("Id", Booking::id).primaryKey()
    val tenantId = uuid("TenantId", Booking::tenantId)
    val facilityId = uuid("FacilityId", Booking::facilityId)
    val startUtc = instant("StartUtc", get = Booking::startUtc)
    val endUtc = instant("EndUtc", get = Booking::endUtc)
    val conduct = string("Conduct", 200, Booking::conduct)
    val description = stringOrNull("Description", 2000, Booking::description)
    val pocName = stringOrNull("PocName", 200, Booking::pocName)
    val pocPhone = stringOrNull("PocPhone", 32, Booking::pocPhone)
    val bookedByMemberId = uuid("BookedByMemberId", Booking::bookedByMemberId)
    val updatedByMemberId = uuidOrNull("UpdatedByMemberId", Booking::updatedByMemberId)
    val unitId = uuidOrNull("UnitId", Booking::unitId)
    val batchId = uuidOrNull("BatchId", Booking::batchId)
    val revision = int("Revision", Booking::revision)
    val createdAt = instant("CreatedAt", get = Booking::createdAt)
    val updatedAt = instant("UpdatedAt", get = Booking::updatedAt)
    val cancelledAt = instantOrNull("CancelledAt", get = Booking::cancelledAt)
    val cancelledByMemberId = uuidOrNull("CancelledByMemberId", Booking::cancelledByMemberId)

    init {
        index("IX_Booking_TenantId_FacilityId_Start_End", tenantId, facilityId, startUtc, endUtc)
        index("IX_Booking_TenantId_StartUtc", tenantId, startUtc)
        index("IX_Booking_TenantId_BookedByMemberId_StartUtc", tenantId, bookedByMemberId, startUtc)
    }

    override fun read(row: Row) =
        Booking(
            id = row[id],
            tenantId = row[tenantId],
            facilityId = row[facilityId],
            startUtc = row[startUtc],
            endUtc = row[endUtc],
            conduct = row[conduct],
            description = row[description],
            pocName = row[pocName],
            pocPhone = row[pocPhone],
            bookedByMemberId = row[bookedByMemberId],
            updatedByMemberId = row[updatedByMemberId],
            unitId = row[unitId],
            batchId = row[batchId],
            revision = row[revision],
            createdAt = row[createdAt],
            updatedAt = row[updatedAt],
            cancelledAt = row[cancelledAt],
            cancelledByMemberId = row[cancelledByMemberId],
        )
}

object BookingCalendarEvents : Table<BookingCalendarEvent>("BookingCalendarEvent") {
    val bookingId = uuid("BookingId", BookingCalendarEvent::bookingId).primaryKey()
    val tenantId = uuid("TenantId", BookingCalendarEvent::tenantId)
    val calendarId = string("CalendarId", 256, BookingCalendarEvent::calendarId)
    val eventId = string("EventId", 64, BookingCalendarEvent::eventId)
    val syncedRevision = int("SyncedRevision", BookingCalendarEvent::syncedRevision)
    val syncedAt = instant("SyncedAt", get = BookingCalendarEvent::syncedAt)

    override fun read(row: Row) =
        BookingCalendarEvent(
            bookingId = row[bookingId],
            tenantId = row[tenantId],
            calendarId = row[calendarId],
            eventId = row[eventId],
            syncedRevision = row[syncedRevision],
            syncedAt = row[syncedAt],
        )
}

object CalendarConnections : Table<CalendarConnection>("CalendarConnection") {
    val id = uuid("Id", CalendarConnection::id).primaryKey()
    val tenantId = uuid("TenantId", CalendarConnection::tenantId)
    val calendarId = string("CalendarId", 256, CalendarConnection::calendarId)
    val status = intEnum("Status", CalendarConnection::status)
    val lastError = stringOrNull("LastError", 1000, CalendarConnection::lastError)
    val verificationCodeHash = stringOrNull("VerificationCodeHash", 64, CalendarConnection::verificationCodeHash)
    val verificationExpiresAt = instantOrNull("VerificationExpiresAt", get = CalendarConnection::verificationExpiresAt)
    val createdAt = instant("CreatedAt", get = CalendarConnection::createdAt)

    init {
        uniqueIndex("UX_CalendarConnection_TenantId", tenantId)
    }

    override fun read(row: Row) =
        CalendarConnection(
            id = row[id],
            tenantId = row[tenantId],
            calendarId = row[calendarId],
            status = row[status],
            lastError = row[lastError],
            verificationCodeHash = row[verificationCodeHash],
            verificationExpiresAt = row[verificationExpiresAt],
            createdAt = row[createdAt],
        )
}

object Facilities : Table<Facility>("Facility") {
    val id = uuid("Id", Facility::id).primaryKey()
    val tenantId = uuid("TenantId", Facility::tenantId)
    val name = string("Name", 100, Facility::name)
    val group = stringOrNull("Group", 100, Facility::group)
    val availableToAll = bool("AvailableToAll", Facility::availableToAll)

    init {
        uniqueIndex("UX_Facility_TenantId_Name", tenantId, name)
    }

    override fun read(row: Row) =
        Facility(id = row[id], tenantId = row[tenantId], name = row[name], group = row[group], availableToAll = row[availableToAll])
}

object FacilityUnitAccesses : Table<FacilityUnitAccess>("FacilityUnitAccess") {
    val id = uuid("Id", FacilityUnitAccess::id).primaryKey()
    val tenantId = uuid("TenantId", FacilityUnitAccess::tenantId)
    val facilityId = uuid("FacilityId", FacilityUnitAccess::facilityId)
    val unitId = uuid("UnitId", FacilityUnitAccess::unitId)

    init {
        uniqueIndex("UX_FacilityUnitAccess_FacilityId_UnitId", facilityId, unitId)
    }

    override fun read(row: Row) =
        FacilityUnitAccess(id = row[id], tenantId = row[tenantId], facilityId = row[facilityId], unitId = row[unitId])
}

object LoginOtps : Table<LoginOtp>("LoginOtp") {
    val id = uuid("Id", LoginOtp::id).primaryKey()
    val phone = string("Phone", 32, LoginOtp::phone)
    val codeHash = string("CodeHash", 256, LoginOtp::codeHash)
    val createdAt = instant("CreatedAt", get = LoginOtp::createdAt)

    init {
        uniqueIndex("UX_LoginOtp_Phone", phone)
    }

    override fun read(row: Row) = LoginOtp(id = row[id], phone = row[phone], codeHash = row[codeHash], createdAt = row[createdAt])
}

object MemberClaimTokens : Table<MemberClaimToken>("MemberClaimToken") {
    val id = uuid("Id", MemberClaimToken::id).primaryKey()
    val userId = uuid("UserId", MemberClaimToken::userId)
    val tenantId = uuid("TenantId", MemberClaimToken::tenantId)
    val tokenHash = string("TokenHash", 64, MemberClaimToken::tokenHash)
    val expiresAt = instant("ExpiresAt", microseconds = true, get = MemberClaimToken::expiresAt)
    val usedAt = instantOrNull("UsedAt", get = MemberClaimToken::usedAt)

    init {
        uniqueIndex("UX_MemberClaimToken_TokenHash", tokenHash)
        index("IX_MemberClaimToken_UserId_TenantId", userId, tenantId)
    }

    override fun read(row: Row) =
        MemberClaimToken(
            id = row[id],
            userId = row[userId],
            tenantId = row[tenantId],
            tokenHash = row[tokenHash],
            expiresAt = row[expiresAt],
            usedAt = row[usedAt],
        )
}

object Units : Table<OrgUnit>("Unit") {
    val id = uuid("Id", OrgUnit::id).primaryKey()
    val tenantId = uuid("TenantId", OrgUnit::tenantId)
    val name = string("Name", 100, OrgUnit::name)

    init {
        uniqueIndex("UX_Unit_TenantId_Name", tenantId, name)
    }

    override fun read(row: Row) = OrgUnit(id = row[id], tenantId = row[tenantId], name = row[name])
}

object OutboxMessages : Table<OutboxMessage>("OutboxMessage") {
    val id = uuid("Id", OutboxMessage::id).primaryKey()
    val tenantId = uuid("TenantId", OutboxMessage::tenantId)
    val type = string("Type", 64, OutboxMessage::type)
    val payload = text("Payload", OutboxMessage::payload)
    val status = intEnum("Status", OutboxMessage::status)
    val attempts = int("Attempts", OutboxMessage::attempts)
    val nextAttemptAt = instant("NextAttemptAt", microseconds = true, get = OutboxMessage::nextAttemptAt)
    val lockedUntil = instantOrNull("LockedUntil", microseconds = true, get = OutboxMessage::lockedUntil)
    val lockedBy = uuidOrNull("LockedBy", OutboxMessage::lockedBy)
    val createdAt = instant("CreatedAt", microseconds = true, get = OutboxMessage::createdAt)
    val completedAt = instantOrNull("CompletedAt", microseconds = true, get = OutboxMessage::completedAt)
    val lastError = stringOrNull("LastError", 1000, OutboxMessage::lastError)

    init {
        index("IX_OutboxMessage_Status_NextAttemptAt", status, nextAttemptAt)
    }

    override fun read(row: Row) =
        OutboxMessage(
            id = row[id],
            tenantId = row[tenantId],
            type = row[type],
            payload = row[payload],
            status = row[status],
            attempts = row[attempts],
            nextAttemptAt = row[nextAttemptAt],
            lockedUntil = row[lockedUntil],
            lockedBy = row[lockedBy],
            createdAt = row[createdAt],
            completedAt = row[completedAt],
            lastError = row[lastError],
        )
}

object RosterEntries : Table<RosterEntry>("RosterEntry") {
    val id = uuid("Id", RosterEntry::id).primaryKey()
    val tenantId = uuid("TenantId", RosterEntry::tenantId)
    val name = string("Name", 200, RosterEntry::name)
    val unit = stringOrNull("Unit", 100, RosterEntry::unit)
    val phone = string("Phone", 32, RosterEntry::phone)

    init {
        uniqueIndex("UX_RosterEntry_TenantId_Phone", tenantId, phone)
    }

    override fun read(row: Row) =
        RosterEntry(id = row[id], tenantId = row[tenantId], name = row[name], unit = row[unit], phone = row[phone])
}

object TelegramLinks : Table<TelegramLink>("TelegramLink") {
    val id = uuid("Id", TelegramLink::id).primaryKey()
    val userId = uuid("UserId", TelegramLink::userId)
    val chatId = stringOrNull("ChatId", 32, TelegramLink::chatId)
    val linkedAt = instantOrNull("LinkedAt", get = TelegramLink::linkedAt)
    val tokenHash = stringOrNull("TokenHash", 64, TelegramLink::tokenHash)
    val tokenExpiresAt = instantOrNull("TokenExpiresAt", microseconds = true, get = TelegramLink::tokenExpiresAt)

    init {
        uniqueIndex("UX_TelegramLink_UserId", userId)
        uniqueIndex("UX_TelegramLink_ChatId", chatId)
        uniqueIndex("UX_TelegramLink_TokenHash", tokenHash)
    }

    override fun read(row: Row) =
        TelegramLink(
            id = row[id],
            userId = row[userId],
            chatId = row[chatId],
            linkedAt = row[linkedAt],
            tokenHash = row[tokenHash],
            tokenExpiresAt = row[tokenExpiresAt],
        )
}

object Tenants : Table<Tenant>("Tenant") {
    val id = uuid("Id", Tenant::id).primaryKey()
    val slug = string("Slug", 63, Tenant::slug)
    val name = string("Name", 200, Tenant::name)
    val timeZone = string("TimeZone", 64, Tenant::timeZone)
    val defaultCountryCode = string("DefaultCountryCode", 4, Tenant::defaultCountryCode)
    val slotMinutes = int("SlotMinutes", Tenant::slotMinutes)
    val status = intEnum("Status", Tenant::status)
    val deleteAfter = instantOrNull("DeleteAfter", get = Tenant::deleteAfter)
    val requireApproval = bool("RequireApproval", Tenant::requireApproval)
    val legacyClaimEnabled = bool("LegacyClaimEnabled", Tenant::legacyClaimEnabled)
    val createdByUserId = uuidOrNull("CreatedByUserId", Tenant::createdByUserId)
    val createdAt = instant("CreatedAt", get = Tenant::createdAt)

    init {
        uniqueIndex("UX_Tenant_Slug", slug)
        index("IX_Tenant_CreatedByUserId", createdByUserId)
    }

    override fun read(row: Row) =
        Tenant(
            id = row[id],
            slug = row[slug],
            name = row[name],
            timeZone = row[timeZone],
            defaultCountryCode = row[defaultCountryCode],
            slotMinutes = row[slotMinutes],
            status = row[status],
            deleteAfter = row[deleteAfter],
            requireApproval = row[requireApproval],
            legacyClaimEnabled = row[legacyClaimEnabled],
            createdByUserId = row[createdByUserId],
            createdAt = row[createdAt],
        )
}

object TenantInvites : Table<TenantInvite>("TenantInvite") {
    val id = uuid("Id", TenantInvite::id).primaryKey()
    val tenantId = uuid("TenantId", TenantInvite::tenantId)
    val tokenHash = string("TokenHash", 64, TenantInvite::tokenHash)
    val role = intEnum("Role", TenantInvite::role)
    val unitId = uuidOrNull("UnitId", TenantInvite::unitId)
    val expiresAt = instant("ExpiresAt", get = TenantInvite::expiresAt)
    val maxUses = int("MaxUses", TenantInvite::maxUses)
    val uses = int("Uses", TenantInvite::uses)
    val revokedAt = instantOrNull("RevokedAt", get = TenantInvite::revokedAt)
    val createdByMemberId = uuid("CreatedByMemberId", TenantInvite::createdByMemberId)
    val createdAt = instant("CreatedAt", get = TenantInvite::createdAt)

    init {
        uniqueIndex("UX_TenantInvite_TokenHash", tokenHash)
        index("IX_TenantInvite_TenantId_CreatedAt", tenantId.asc(), createdAt.desc())
    }

    override fun read(row: Row) =
        TenantInvite(
            id = row[id],
            tenantId = row[tenantId],
            tokenHash = row[tokenHash],
            role = row[role],
            unitId = row[unitId],
            expiresAt = row[expiresAt],
            maxUses = row[maxUses],
            uses = row[uses],
            revokedAt = row[revokedAt],
            createdByMemberId = row[createdByMemberId],
            createdAt = row[createdAt],
        )
}

object TenantMembers : Table<TenantMember>("TenantMember") {
    val id = uuid("Id", TenantMember::id).primaryKey()
    val tenantId = uuid("TenantId", TenantMember::tenantId)
    val userId = uuidOrNull("UserId", TenantMember::userId)
    val displayName = string("DisplayName", 200, TenantMember::displayName)
    val phone = stringOrNull("Phone", 32, TenantMember::phone)
    val unitId = uuidOrNull("UnitId", TenantMember::unitId)
    val role = intEnum("Role", TenantMember::role)
    val notificationScope = intEnum("NotificationScope", TenantMember::notificationScope)
    val status = intEnum("Status", TenantMember::status)
    val legacyChatId = stringOrNull("LegacyChatId", 32, TenantMember::legacyChatId)
    val createdAt = instant("CreatedAt", get = TenantMember::createdAt)

    init {
        uniqueIndex("UX_TenantMember_TenantId_Phone", tenantId, phone)
        uniqueIndex("UX_TenantMember_TenantId_UserId", tenantId, userId)
        index("IX_TenantMember_UserId", userId)
    }

    override fun read(row: Row) =
        TenantMember(
            id = row[id],
            tenantId = row[tenantId],
            userId = row[userId],
            displayName = row[displayName],
            phone = row[phone],
            unitId = row[unitId],
            role = row[role],
            notificationScope = row[notificationScope],
            status = row[status],
            legacyChatId = row[legacyChatId],
            createdAt = row[createdAt],
        )
}

object UserAccounts : Table<UserAccount>("UserAccount") {
    val id = uuid("Id", UserAccount::id).primaryKey()
    val clerkUserId = string("ClerkUserId", 64, UserAccount::clerkUserId)
    val name = stringOrNull("Name", 200, UserAccount::name)
    val email = stringOrNull("Email", 320, UserAccount::email)
    val createdAt = instant("CreatedAt", get = UserAccount::createdAt)
    val deletedAt = instantOrNull("DeletedAt", get = UserAccount::deletedAt)

    init {
        uniqueIndex("UX_UserAccount_ClerkUserId", clerkUserId)
    }

    override fun read(row: Row) =
        UserAccount(
            id = row[id],
            clerkUserId = row[clerkUserId],
            name = row[name],
            email = row[email],
            createdAt = row[createdAt],
            deletedAt = row[deletedAt],
        )
}

/** Every table the API has, which is what the schema is made from and checked against. In the order the tables are created in. */
object Tables {
    val all: List<Table<*>> =
        listOf(
            AuditEntries,
            Bookings,
            BookingCalendarEvents,
            CalendarConnections,
            Facilities,
            FacilityUnitAccesses,
            LoginOtps,
            MemberClaimTokens,
            OutboxMessages,
            RosterEntries,
            TelegramLinks,
            Tenants,
            TenantInvites,
            TenantMembers,
            Units,
            UserAccounts,
        )

    /** By name, as the database has it: `Tables.named("Booking")`. */
    fun named(name: String): Table<*> = all.first { it.tableName == name }
}

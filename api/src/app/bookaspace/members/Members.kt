package app.bookaspace.members

import app.bookaspace.accounts.Accounts
import app.bookaspace.data.Database
import app.bookaspace.data.insertAll
import app.bookaspace.data.saveWhere
import app.bookaspace.data.timestamp
import app.bookaspace.tenants.Teams
import app.bookaspace.tenants.Tenants
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.dao.id.java.UUIDTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/** A person's place in an organisation. It exists before the person signs in, when they are on the roster or invited. The `members` table. */
object Members : UUIDTable("members") {
    val tenantId = reference("tenant_id", Tenants, onDelete = ReferenceOption.CASCADE)

    /** Who it is, once they have signed in and joined. */
    val accountId = optReference("account_id", Accounts, onDelete = ReferenceOption.SET_NULL)
    val displayName = varchar("display_name", 200)
    val phone = varchar("phone", 32).nullable()
    val teamId = optReference("team_id", Teams, onDelete = ReferenceOption.SET_NULL)
    val role = enumerationByName<MemberRole>("role", 16).default(MemberRole.Member)
    val notificationScope = enumerationByName<NotificationScope>("notification_scope", 16).default(NotificationScope.None)
    val status = enumerationByName<MemberStatus>("status", 16).default(MemberStatus.Active)

    /** The Telegram chat from before Telegram was linked to accounts. Only phone sign-in uses it. */
    val legacyTelegramChatId = varchar("legacy_telegram_chat_id", 32).nullable()
    val createdAt = timestamp("created_at")
    val updatedAt = timestamp("updated_at")

    init {
        uniqueIndex("ux_members_tenant_phone", tenantId, phone)
        uniqueIndex("ux_members_tenant_account", tenantId, accountId)
    }
}

/** A link that lets someone join an organisation. The `invites` table. */
object Invites : UUIDTable("invites") {
    val tenantId = reference("tenant_id", Tenants, onDelete = ReferenceOption.CASCADE)

    /** Only a hash is kept, so a copy of the database can't be used to join. */
    val tokenHash = varchar("token_hash", 64).uniqueIndex("ux_invites_token_hash")
    val role = enumerationByName<MemberRole>("role", 16).default(MemberRole.Member)
    val teamId = optReference("team_id", Teams, onDelete = ReferenceOption.SET_NULL)
    val expiresAt = timestamp("expires_at")
    val maxUses = integer("max_uses")
    val uses = integer("uses").default(0)
    val revokedAt = timestamp("revoked_at").nullable()

    /** Whoever made it. Nobody, if they have been removed since. */
    val createdByMemberId = optReference("created_by_member_id", Members, onDelete = ReferenceOption.SET_NULL)
    val createdAt = timestamp("created_at")

    init {
        index("ix_invites_tenant_created", false, tenantId, createdAt)
    }
}

/** Lets someone who signed in take over a member who was on the roster, once they have shown they own the phone number. The `member_claim_tokens` table. */
object MemberClaimTokens : UUIDTable("member_claim_tokens") {
    val accountId = reference("account_id", Accounts, onDelete = ReferenceOption.CASCADE)
    val tenantId = reference("tenant_id", Tenants, onDelete = ReferenceOption.CASCADE)
    val tokenHash = varchar("token_hash", 64).uniqueIndex("ux_member_claim_tokens_token_hash")
    val expiresAt = timestamp("expires_at")
    val usedAt = timestamp("used_at").nullable()

    init {
        index("ix_member_claim_tokens_account_tenant", false, accountId, tenantId)
    }
}

@Serializable
enum class MemberRole {
    Member,
    Admin,
}

/** Whose bookings someone is told about. */
@Serializable
enum class NotificationScope {
    None,
    Team,
    All,
}

@Serializable
enum class MemberStatus {
    Active,
    Pending,
    Unclaimed,

    /** Gone from the organisation, but kept so what they booked still says who booked it. */
    Removed,
}

data class Member(
    val id: UUID,
    val tenantId: UUID,
    val accountId: UUID? = null,
    val displayName: String,
    val phone: String? = null,
    val teamId: UUID? = null,
    val role: MemberRole = MemberRole.Member,
    val notificationScope: NotificationScope = NotificationScope.None,
    val status: MemberStatus = MemberStatus.Active,
    val legacyTelegramChatId: String? = null,
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = createdAt,
) {
    val isAdmin: Boolean get() = role == MemberRole.Admin
    val isActive: Boolean get() = status == MemberStatus.Active

    /**
     * What is left of the place when the person's account is deleted: not an admin, not told anything, not found by their number, and their name is not kept.
     * The place stays, as bookings refer to it.
     */
    fun detached(at: Instant): Member =
        copy(
            displayName = FORMER_MEMBER_NAME,
            phone = null,
            legacyTelegramChatId = null,
            role = MemberRole.Member,
            notificationScope = NotificationScope.None,
            status = MemberStatus.Removed,
            updatedAt = at,
        )

    companion object {
        const val FORMER_MEMBER_NAME = "Former member"
    }
}

data class Invite(
    val id: UUID,
    val tenantId: UUID,
    val tokenHash: String,
    val role: MemberRole = MemberRole.Member,
    val teamId: UUID? = null,
    val expiresAt: Instant,
    val maxUses: Int,
    val uses: Int = 0,
    val revokedAt: Instant? = null,
    val createdByMemberId: UUID? = null,
    val createdAt: Instant = Instant.now(),
) {
    fun isUsable(at: Instant): Boolean = revokedAt == null && expiresAt > at && uses < maxUses
}

data class MemberClaimToken(
    val id: UUID,
    val accountId: UUID,
    val tenantId: UUID,
    val tokenHash: String,
    val expiresAt: Instant,
    val usedAt: Instant? = null,
) {
    fun isUsable(at: Instant): Boolean = usedAt == null && expiresAt > at
}

/** The members package: members, invites and claim tokens. Aggregate root: [Member]. */
class MemberRepository(private val db: Database) {
    suspend fun find(id: UUID): Member? = db.transaction { Members.selectAll().where { Members.id eq id }.firstOrNull()?.toMember() }

    /** Inside the organisation, so an ID from another organisation finds nothing. */
    suspend fun find(tenantId: UUID, id: UUID): Member? =
        db.transaction { Members.selectAll().where { (Members.tenantId eq tenantId) and (Members.id eq id) }.firstOrNull()?.toMember() }

    suspend fun findByAccount(tenantId: UUID, accountId: UUID): Member? =
        db.transaction { Members.selectAll().where { (Members.tenantId eq tenantId) and (Members.accountId eq accountId) }.firstOrNull()?.toMember() }

    suspend fun findByPhone(tenantId: UUID, phone: String): Member? =
        db.transaction { Members.selectAll().where { (Members.tenantId eq tenantId) and (Members.phone eq phone) }.firstOrNull()?.toMember() }

    suspend fun findByPhones(tenantId: UUID, phones: Collection<String>): List<Member> =
        db.transaction { Members.selectAll().where { (Members.tenantId eq tenantId) and (Members.phone inList phones) }.map { it.toMember() } }

    /** The member, held until the transaction ends. */
    suspend fun lock(tenantId: UUID, id: UUID): Member? =
        db.transaction { Members.selectAll().where { (Members.tenantId eq tenantId) and (Members.id eq id) }.forUpdate().firstOrNull()?.toMember() }

    /**
     * The admins who are active, held until the transaction ends: so that no other change can be made to them until then, and two admins making each other
     * members at the same moment would not each see the other still there.
     */
    suspend fun lockActiveAdmins(tenantId: UUID): List<Member> =
        db.transaction {
            Members.selectAll()
                .where { (Members.tenantId eq tenantId) and (Members.role eq MemberRole.Admin) and (Members.status eq MemberStatus.Active) }
                .orderBy(Members.id to SortOrder.ASC)
                .forUpdate()
                .map { it.toMember() }
        }

    /** The members who have not signed in and whose old Telegram chat is [chatId], held until the transaction ends: so that of several accounts claiming from one chat only one gets it. */
    suspend fun lockUnclaimedByChat(tenantId: UUID, chatId: String): List<Member> =
        db.transaction {
            Members.selectAll()
                .where {
                    (Members.tenantId eq tenantId) and (Members.legacyTelegramChatId eq chatId) and Members.accountId.isNull() and (Members.status eq MemberStatus.Unclaimed)
                }
                .orderBy(Members.id to SortOrder.ASC)
                .forUpdate()
                .map { it.toMember() }
        }

    suspend fun ofTenant(tenantId: UUID, includeRemoved: Boolean = true): List<Member> =
        db.transaction {
            Members.selectAll()
                .where { (Members.tenantId eq tenantId) and (if (includeRemoved) Op.TRUE else Members.status neq MemberStatus.Removed) }
                .orderBy(Members.displayName to SortOrder.ASC, Members.createdAt to SortOrder.ASC)
                .map { it.toMember() }
        }

    /** Every place the account has, in any organisation. With [forUpdate] they are held until the transaction ends. */
    suspend fun ofAccount(accountId: UUID, forUpdate: Boolean = false): List<Member> =
        db.transaction {
            val query = Members.selectAll().where { Members.accountId eq accountId }.orderBy(Members.createdAt)
            (if (forUpdate) query.forUpdate() else query).map { it.toMember() }
        }

    suspend fun hasActiveAdmin(tenantId: UUID): Boolean =
        db.transaction { !Members.selectAll().where { (Members.tenantId eq tenantId) and (Members.role eq MemberRole.Admin) and (Members.status eq MemberStatus.Active) }.empty() }

    /** How many are in the organisation, not counting those who were removed. */
    suspend fun countNotRemoved(tenantId: UUID): Long =
        db.transaction { Members.select(Members.id.count()).where { (Members.tenantId eq tenantId) and (Members.status neq MemberStatus.Removed) }.single()[Members.id.count()] }

    /** How many are in the team, not counting those who were removed. */
    suspend fun countInTeam(tenantId: UUID, teamId: UUID): Long =
        db.transaction {
            Members.select(Members.id.count()).where { (Members.tenantId eq tenantId) and (Members.teamId eq teamId) and (Members.status neq MemberStatus.Removed) }.single()[Members.id.count()]
        }

    /** How many are in each organisation, not counting those who were removed; an organisation with nobody is not in it. */
    suspend fun countNotRemovedByTenant(): Map<UUID, Int> =
        db.transaction {
            val count = Members.id.count()
            Members.select(Members.tenantId, count).where { Members.status neq MemberStatus.Removed }.groupBy(Members.tenantId).associate { it[Members.tenantId].value to it[count].toInt() }
        }

    /** What each of the members of the organisation with these IDs is called now. */
    suspend fun displayNames(tenantId: UUID, ids: Collection<UUID>): Map<UUID, String> =
        db.transaction {
            if (ids.isEmpty()) emptyMap()
            else Members.select(Members.id, Members.displayName).where { (Members.tenantId eq tenantId) and (Members.id inList ids.toSet()) }.associate { it[Members.id].value to it[Members.displayName] }
        }

    suspend fun countByStatus(): Map<MemberStatus, Long> = db.transaction {
        val count = Members.id.count()
        Members.select(Members.status, count).groupBy(Members.status).associate { it[Members.status] to it[count] }
    }

    /**
     * Gives the account's places that are called [before] the name [after], and returns those it changed. Only while a place is still called [before], so a
     * request at the same moment does not change it twice. A place that was removed keeps its name.
     */
    suspend fun renameFollowing(accountId: UUID, before: String, after: String, at: Instant): List<Member> =
        db.transaction {
            Members.selectAll().where { (Members.accountId eq accountId) and (Members.displayName eq before) and (Members.status neq MemberStatus.Removed) }
                .map { it.toMember() }
                .filter { place ->
                    Members.update({ (Members.id eq place.id) and (Members.displayName eq before) }) {
                        it[displayName] = after
                        it[updatedAt] = at
                    } > 0
                }
                .map { it.copy(displayName = after, updatedAt = at) }
        }

    /** Adds one. A phone number or account that is already in the organisation is refused with a duplicate-key error. */
    suspend fun insert(member: Member) {
        db.transaction { Members.insert { it.write(member) } }
    }

    /** Adds the member, or changes the one with its ID. */
    suspend fun save(member: Member) {
        db.transaction { Members.saveWhere({ Members.id eq member.id }) { it.write(member) } }
    }

    /** Those of [ids] that are in the organisation, including those who have left. */
    suspend fun findAll(tenantId: UUID, ids: Collection<UUID>): List<Member> =
        db.transaction { if (ids.isEmpty()) emptyList() else Members.selectAll().where { (Members.tenantId eq tenantId) and (Members.id inList ids) }.map { it.toMember() } }

    /** Those that exist, in whichever organisation. */
    suspend fun findAll(ids: Collection<UUID>): List<Member> =
        db.transaction { if (ids.isEmpty()) emptyList() else Members.selectAll().where { Members.id inList ids }.map { it.toMember() } }

    /** Adds many at once, in one round trip. If one is refused, none are added. */
    suspend fun insertAll(members: List<Member>) {
        db.transaction { Members.insertAll(members) { write(it) } }
    }

    suspend fun delete(tenantId: UUID, id: UUID): Boolean = db.transaction { Members.deleteWhere { (Members.tenantId eq tenantId) and (Members.id eq id) } > 0 }

    suspend fun findInvite(tenantId: UUID, id: UUID): Invite? =
        db.transaction { Invites.selectAll().where { (Invites.tenantId eq tenantId) and (Invites.id eq id) }.firstOrNull()?.toInvite() }

    suspend fun findInviteByTokenHash(tokenHash: String): Invite? = db.transaction { Invites.selectAll().where { Invites.tokenHash eq tokenHash }.firstOrNull()?.toInvite() }

    /** The latest [limit], newest first. */
    suspend fun invites(tenantId: UUID, limit: Int = 100): List<Invite> =
        db.transaction { Invites.selectAll().where { Invites.tenantId eq tenantId }.orderBy(Invites.createdAt to SortOrder.DESC).limit(limit).map { it.toInvite() } }

    /** How many can still be used. */
    suspend fun countUsableInvites(tenantId: UUID, at: Instant): Long =
        db.transaction {
            Invites.select(Invites.id.count())
                .where { (Invites.tenantId eq tenantId) and Invites.revokedAt.isNull() and (Invites.expiresAt greater at) and (Invites.uses less Invites.maxUses) }
                .single()[Invites.id.count()]
        }

    suspend fun insertInvite(invite: Invite) {
        db.transaction { Invites.insert { it.write(invite) } }
    }

    suspend fun saveInvite(invite: Invite) {
        db.transaction { Invites.saveWhere({ Invites.id eq invite.id }) { it.write(invite) } }
    }

    /** Those that exist, in whichever organisation. */
    suspend fun findInvites(ids: Collection<UUID>): List<Invite> =
        db.transaction { if (ids.isEmpty()) emptyList() else Invites.selectAll().where { Invites.id inList ids }.map { it.toInvite() } }

    /** Adds many at once, in one round trip. If one is refused, none are added. */
    suspend fun insertInvites(invites: List<Invite>) {
        db.transaction { Invites.insertAll(invites) { write(it) } }
    }

    /** Stops the invite from working, unless it was stopped already (it keeps the time it was). False if it was. */
    suspend fun revokeInvite(tenantId: UUID, id: UUID, at: Instant): Boolean =
        db.transaction { Invites.update({ (Invites.tenantId eq tenantId) and (Invites.id eq id) and Invites.revokedAt.isNull() }) { it[revokedAt] = at } > 0 }

    /** Counts one use, if it is still usable: so two people can't both use the last use. False if it is not. */
    suspend fun useInvite(id: UUID, at: Instant): Boolean =
        db.transaction {
            val invite = Invites.selectAll().where { Invites.id eq id }.forUpdate().firstOrNull()?.toInvite()
            if (invite == null || !invite.isUsable(at)) return@transaction false
            Invites.update({ Invites.id eq id }) { it[uses] = invite.uses + 1 }
            true
        }

    /** The claim token that has not been used and has not expired, held until the transaction ends: so that it is used at most once, however many open it at the same moment. */
    suspend fun lockUsableClaimToken(tokenHash: String, at: Instant): MemberClaimToken? =
        db.transaction {
            MemberClaimTokens.selectAll()
                .where { (MemberClaimTokens.tokenHash eq tokenHash) and MemberClaimTokens.usedAt.isNull() and (MemberClaimTokens.expiresAt greater at) }
                .forUpdate()
                .firstOrNull()
                ?.toClaimToken()
        }

    suspend fun findClaimToken(id: UUID): MemberClaimToken? = db.transaction { MemberClaimTokens.selectAll().where { MemberClaimTokens.id eq id }.firstOrNull()?.toClaimToken() }

    suspend fun claimTokens(accountId: UUID, tenantId: UUID): List<MemberClaimToken> =
        db.transaction {
            MemberClaimTokens.selectAll().where { (MemberClaimTokens.accountId eq accountId) and (MemberClaimTokens.tenantId eq tenantId) }.map { it.toClaimToken() }
        }

    suspend fun saveClaimToken(token: MemberClaimToken) {
        db.transaction { MemberClaimTokens.saveWhere({ MemberClaimTokens.id eq token.id }) { it.write(token) } }
    }

    suspend fun findClaimTokens(ids: Collection<UUID>): List<MemberClaimToken> =
        db.transaction { if (ids.isEmpty()) emptyList() else MemberClaimTokens.selectAll().where { MemberClaimTokens.id inList ids }.map { it.toClaimToken() } }

    /** Adds many at once, in one round trip. If one is refused, none are added. */
    suspend fun insertClaimTokens(tokens: List<MemberClaimToken>) {
        db.transaction { MemberClaimTokens.insertAll(tokens) { write(it) } }
    }

    /** Every claim token the account has, in any organisation. */
    suspend fun deleteAllClaimTokens(accountId: UUID) {
        db.transaction { MemberClaimTokens.deleteWhere { MemberClaimTokens.accountId eq accountId } }
    }

    suspend fun deleteUnusedClaimTokens(accountId: UUID, tenantId: UUID) {
        db.transaction {
            MemberClaimTokens.deleteWhere {
                (MemberClaimTokens.accountId eq accountId) and (MemberClaimTokens.tenantId eq tenantId) and MemberClaimTokens.usedAt.isNull()
            }
        }
    }

    private fun UpdateBuilder<*>.write(m: Member) {
        this[Members.id] = m.id
        this[Members.tenantId] = m.tenantId
        this[Members.accountId] = m.accountId
        this[Members.displayName] = m.displayName
        this[Members.phone] = m.phone
        this[Members.teamId] = m.teamId
        this[Members.role] = m.role
        this[Members.notificationScope] = m.notificationScope
        this[Members.status] = m.status
        this[Members.legacyTelegramChatId] = m.legacyTelegramChatId
        this[Members.createdAt] = m.createdAt
        this[Members.updatedAt] = m.updatedAt
    }

    private fun UpdateBuilder<*>.write(i: Invite) {
        this[Invites.id] = i.id
        this[Invites.tenantId] = i.tenantId
        this[Invites.tokenHash] = i.tokenHash
        this[Invites.role] = i.role
        this[Invites.teamId] = i.teamId
        this[Invites.expiresAt] = i.expiresAt
        this[Invites.maxUses] = i.maxUses
        this[Invites.uses] = i.uses
        this[Invites.revokedAt] = i.revokedAt
        this[Invites.createdByMemberId] = i.createdByMemberId
        this[Invites.createdAt] = i.createdAt
    }

    private fun UpdateBuilder<*>.write(t: MemberClaimToken) {
        this[MemberClaimTokens.id] = t.id
        this[MemberClaimTokens.accountId] = t.accountId
        this[MemberClaimTokens.tenantId] = t.tenantId
        this[MemberClaimTokens.tokenHash] = t.tokenHash
        this[MemberClaimTokens.expiresAt] = t.expiresAt
        this[MemberClaimTokens.usedAt] = t.usedAt
    }

    private fun ResultRow.toMember() =
        Member(
            this[Members.id].value, this[Members.tenantId].value, this[Members.accountId]?.value, this[Members.displayName], this[Members.phone], this[Members.teamId]?.value,
            this[Members.role], this[Members.notificationScope], this[Members.status], this[Members.legacyTelegramChatId], this[Members.createdAt], this[Members.updatedAt],
        )

    private fun ResultRow.toInvite() =
        Invite(
            this[Invites.id].value, this[Invites.tenantId].value, this[Invites.tokenHash], this[Invites.role], this[Invites.teamId]?.value, this[Invites.expiresAt],
            this[Invites.maxUses], this[Invites.uses], this[Invites.revokedAt], this[Invites.createdByMemberId]?.value, this[Invites.createdAt],
        )

    private fun ResultRow.toClaimToken() =
        MemberClaimToken(
            this[MemberClaimTokens.id].value, this[MemberClaimTokens.accountId].value, this[MemberClaimTokens.tenantId].value, this[MemberClaimTokens.tokenHash],
            this[MemberClaimTokens.expiresAt], this[MemberClaimTokens.usedAt],
        )
}

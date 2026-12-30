package app.bookaspace.legacy

import app.bookaspace.auth.Principal
import app.bookaspace.data.PhoneNumbers
import app.bookaspace.data.Repositories
import app.bookaspace.members.Member
import app.bookaspace.members.MemberStatus
import app.bookaspace.tenants.Tenant
import io.ktor.openapi.JsonSchema
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.principal
import java.util.UUID
import kotlinx.serialization.Serializable

/** The claim of the sign-in cookie that holds the phone number. */
const val PHONE_CLAIM = "Phone"

/** The phone number the cookie was made for, or null if nobody is signed in with one. */
val ApplicationCall.phone: String? get() = principal<Principal>()?.claim(PHONE_CLAIM)

/** A person as the phone number sign-in's endpoints show them. */
@Serializable
@JsonSchema.Title("User")
class PhoneUser(
    val teamName: String?,
    val name: String,
    val phone: String?,
    val telegramChatId: String?,
    val notificationGroup: String,
    val isAdmin: Boolean,
    /** Always 0: it was the row of the spreadsheet these were once kept in. */
    val row: Int = 0,
) {
    companion object {
        fun of(member: Member, teamNames: Map<UUID, String>) =
            PhoneUser(
                member.teamId?.let(teamNames::get),
                member.displayName,
                PhoneNumbers.toApi(member.phone),
                member.legacyTelegramChatId,
                member.notificationScope.name,
                member.isAdmin,
            )
    }
}

/**
 * The people the phone number sign-in knows: the members of the organisation named by [slug], found by their phone number in the form the API
 * uses (`6591234567`). Somebody who has left is not one of them.
 */
class PhoneUsers(private val repos: Repositories, val slug: String?) {
    @Volatile
    private var tenantId: UUID? = null

    /** The organisation the phone number sign-in is for, as it is now: its settings can change. */
    suspend fun tenant(): Tenant {
        tenantId?.let { id -> repos.tenants.find(id)?.let { return it } }
        val slug = slug?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("PHONE_TENANT_SLUG is required for the phone number sign-in: the slug of the organisation it is for.")
        val tenant = repos.tenants.findBySlug(slug)
            ?: throw IllegalStateException("There is no tenant with the slug '$slug'. Set PHONE_TENANT_SLUG to the organisation the phone number sign-in is for.")
        return tenant.also { tenantId = it.id }
    }

    suspend fun tenantId(): UUID = tenantId ?: tenant().id

    suspend fun find(phone: String?): Member? {
        val stored = PhoneNumbers.toStored(phone) ?: return null
        return repos.members.findByPhone(tenantId(), stored)?.takeIf { it.status != MemberStatus.Removed }
    }

    suspend fun get(phone: String?): Member = find(phone) ?: throw IllegalStateException("User does not exist.")

    suspend fun all(): List<Member> = repos.members.ofTenant(tenantId()).filter { it.status != MemberStatus.Removed }.sortedBy { it.createdAt }

    suspend fun toUser(member: Member): PhoneUser = toUsers(listOf(member)).single()

    suspend fun toUsers(members: List<Member>): List<PhoneUser> {
        val teams = repos.tenants.teams(tenantId()).associate { it.id to it.name }
        return members.map { PhoneUser.of(it, teams) }
    }
}

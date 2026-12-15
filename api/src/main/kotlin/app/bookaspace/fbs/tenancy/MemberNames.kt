package app.bookaspace.fbs.tenancy

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.data.entities.TenantMember
import app.bookaspace.fbs.data.entities.TenantMembers
import app.bookaspace.fbs.data.entities.UserAccount

/**
 * What somebody is called in an organisation. It starts as the name on their account, and can be made something else there, by
 * them or an admin (a rank and name, say). One that is still the name on their account follows it: changing the name with Clerk
 * changes it in every organisation where it hasn't been made different.
 */
object MemberNames {
    /** The longest a name in an organisation can be. */
    const val MAX_LENGTH = 200

    /** The name an account gives somebody in an organisation: its name, or its email if it has none. */
    fun of(account: UserAccount): String? {
        val name = account.name ?: account.email
        return if (name != null && name.length > MAX_LENGTH) name.substring(0, MAX_LENGTH) else name
    }

    /**
     * Gives the account's places that were called what its name was ([before]) the name it has now, and writes
     * down in each organisation that they changed it. A place that has been left keeps the name it had.
     */
    suspend fun followAccount(db: Database, audit: AuditLog, account: UserAccount, before: String?) {
        val after = of(account)
        if (before == null || after == null || before == after) return

        val places = db.select(TenantMembers, "WHERE UserId = ? AND DisplayName = ? AND Status <> ?", account.id, before, MemberStatus.Removed)
        for (place: TenantMember in places) {
            // Only while it is still what it was, so a request at the same moment doesn't write it down twice
            val renamed = db.execute("UPDATE TenantMember SET DisplayName = ? WHERE Id = ? AND DisplayName = ?", after, place.id, before)
            if (renamed > 0) {
                audit.write(place.tenantId, place.id, "member.renamed", "Changed their name, with the name on their account.", "member", place.id)
            }
        }
    }
}

package app.bookaspace.data

import app.bookaspace.accounts.AccountRepository
import app.bookaspace.audit.AuditRepository
import app.bookaspace.bookings.BookingRepository
import app.bookaspace.facilities.FacilityRepository
import app.bookaspace.legacy.PhoneSignInRepository
import app.bookaspace.members.MemberRepository
import app.bookaspace.outbox.OutboxRepository
import app.bookaspace.telegram.TelegramLinkRepository
import app.bookaspace.tenants.TenantRepository

/**
 * One repository for each aggregate root. They share [db], so a use case that needs several in one transaction opens it once and calls them inside it:
 *
 * ```
 * db.transaction(retry = true) {
 *     val facility = repos.facilities.lock(tenantId, listOf(id)).single()
 *     repos.bookings.insert(booking)
 * }
 * ```
 */
class Repositories(val db: Database) {
    val accounts = AccountRepository(db)
    val tenants = TenantRepository(db)
    val members = MemberRepository(db)
    val facilities = FacilityRepository(db)
    val bookings = BookingRepository(db)
    val telegram = TelegramLinkRepository(db)
    val outbox = OutboxRepository(db)
    val audit = AuditRepository(db)
    val phoneSignIn = PhoneSignInRepository(db)
}

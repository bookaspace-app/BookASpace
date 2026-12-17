package app.bookaspace.fbs.data

import app.bookaspace.fbs.accounts.AccountRepository
import app.bookaspace.fbs.audit.AuditRepository
import app.bookaspace.fbs.bookings.BookingRepository
import app.bookaspace.fbs.facilities.FacilityRepository
import app.bookaspace.fbs.legacy.PhoneSignInRepository
import app.bookaspace.fbs.members.MemberRepository
import app.bookaspace.fbs.outbox.OutboxRepository
import app.bookaspace.fbs.telegram.TelegramLinkRepository
import app.bookaspace.fbs.tenants.TenantRepository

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

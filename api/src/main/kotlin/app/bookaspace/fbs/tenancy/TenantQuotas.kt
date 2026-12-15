package app.bookaspace.fbs.tenancy

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.MemberStatus
import app.bookaspace.fbs.telemetry.FbsMetrics
import app.bookaspace.fbs.telemetry.tags
import java.time.Clock
import java.time.Duration
import java.util.UUID

/** Why something can't be made: what to tell whoever asked, and a code that says which limit it is. */
data class QuotaRefusal(val reason: String, val code: String)

/**
 * What an organisation can have, and make in a day, so that one can't use up what all of them share. Each is looked at just
 * before what it is about is made, so that a number of them made at the same moment can go a little over: it is to stop
 * the database being filled, and not to be exact.
 */
class TenantQuotas(private val db: Database, private val limits: TenantLimits, private val metrics: FbsMetrics, private val clock: Clock = Clock.systemUTC()) {
    suspend fun checkUnit(tenantId: UUID): QuotaRefusal? {
        val count = db.count("SELECT COUNT(*) FROM Unit WHERE TenantId = ?", tenantId)
        return if (count >= limits.maxUnits) refused("An organisation can have ${limits.maxUnits} units. Delete one that isn't needed.", "unit-limit") else null
    }

    suspend fun checkFacility(tenantId: UUID): QuotaRefusal? {
        val count = db.count("SELECT COUNT(*) FROM Facility WHERE TenantId = ?", tenantId)
        return if (count >= limits.maxFacilities) refused("An organisation can have ${limits.maxFacilities} facilities. Delete one that isn't needed.", "facility-limit") else null
    }

    /** Whether one more person can be in: somebody who was removed and is being let back in is one more. */
    suspend fun checkMember(tenantId: UUID): QuotaRefusal? {
        val count = db.count("SELECT COUNT(*) FROM TenantMember WHERE TenantId = ? AND Status <> ?", tenantId, MemberStatus.Removed)
        return if (count >= limits.maxMembers) refused("An organisation can have ${limits.maxMembers} people. Remove somebody who isn't needed.", "member-limit") else null
    }

    /** Whether [adding] more bookings can be made, on top of what has been in the last 24 hours. */
    suspend fun checkBookings(tenantId: UUID, adding: Int): QuotaRefusal? {
        val since = clock.instant().minus(Duration.ofHours(24))
        val made = db.count("SELECT COUNT(*) FROM Booking WHERE TenantId = ? AND CreatedAt > ?", tenantId, since)
        return if (made + adding > limits.maxBookingsPerDay) {
            refused(
                "An organisation can make ${limits.maxBookingsPerDay} bookings in a day, and this one has made $made in the last 24 hours. Try again later.",
                "booking-limit",
            )
        } else {
            null
        }
    }

    /** The refusal, counted by which limit it was: somebody at a limit is somebody to talk to, or to stop. */
    private fun refused(reason: String, code: String): QuotaRefusal {
        metrics.quotaRefusals.add(1, tags("limit" to code))
        return QuotaRefusal(reason, code)
    }
}

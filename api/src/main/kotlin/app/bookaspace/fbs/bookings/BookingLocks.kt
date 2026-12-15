package app.bookaspace.fbs.bookings

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.Booking
import app.bookaspace.fbs.data.entities.Bookings
import java.time.Instant
import java.util.UUID

/**
 * What everything that books a facility, or moves a booking, does before it decides anything, see `DatabaseBookingService` for why. Both have to be
 * called in a transaction: the rows are held until it ends.
 */
object BookingLocks {
    /**
     * Takes the facilities' rows, holding them until the transaction ends. They are taken in order of
     * their IDs, so two requests that need the same facilities can't each hold one the other is waiting for.
     */
    suspend fun lockFacilities(db: Database, tenantId: UUID, facilityIds: List<UUID>) {
        if (facilityIds.isEmpty()) return
        db.query("SELECT Id FROM Facility WHERE TenantId = ? AND Id IN (?) ORDER BY Id FOR UPDATE", tenantId, facilityIds) { it.string(1) }
    }

    /**
     * The bookings that overlap the times, read so that they are as they are now and stay as they are
     * until the transaction ends.
     */
    suspend fun findBookingsBetween(
        db: Database,
        tenantId: UUID,
        facilityIds: List<UUID>,
        from: Instant,
        to: Instant,
        excluding: UUID?,
    ): List<Booking> {
        if (facilityIds.isEmpty()) return emptyList()
        val except = excluding ?: UUID(0, 0)
        return db.query(
            "SELECT ${Bookings.columnList("b")} FROM Booking b WHERE b.TenantId = ? AND b.FacilityId IN (?) AND b.CancelledAt IS NULL " +
                "AND b.StartUtc < ? AND b.EndUtc > ? AND b.Id <> ? FOR UPDATE",
            tenantId,
            facilityIds,
            to,
            from,
            except,
        ) { Bookings.read(it) }
    }
}

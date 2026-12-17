package app.bookaspace.fbs.bookings

import app.bookaspace.fbs.data.Database
import app.bookaspace.fbs.data.entities.Booking
import app.bookaspace.fbs.data.entities.Bookings
import app.bookaspace.fbs.data.entities.Facilities
import app.bookaspace.fbs.data.entities.toBooking
import java.time.Instant
import java.util.UUID
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll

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
        db.transaction {
            Facilities.select(Facilities.id).where { (Facilities.tenantId eq tenantId) and (Facilities.id inList facilityIds) }.orderBy(Facilities.id).forUpdate().toList()
        }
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
        return db.transaction {
            Bookings.selectAll()
                .where {
                    (Bookings.tenantId eq tenantId) and (Bookings.facilityId inList facilityIds) and Bookings.cancelledAt.isNull() and
                        (Bookings.startUtc less to) and (Bookings.endUtc greater from) and (Bookings.id neq except)
                }
                .forUpdate()
                .map { it.toBooking() }
        }
    }
}

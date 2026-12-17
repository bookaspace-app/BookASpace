package app.bookaspace.fbs.tenancy

import app.bookaspace.fbs.config.Configuration

/**
 * The `Limits` section of the configuration.
 *
 * @property maxTenantsPerUser How many organisations one person can make, so signing up isn't a way to fill the database.
 * @property maxActiveInvites How many invite links an organisation can have going at once, so a link that is shared further than it should be can be seen and stopped.
 * @property maxTeams How many teams an organisation can have.
 * @property maxFacilities How many facilities an organisation can have.
 * @property maxMembers How many people an organisation can have, counting those waiting to be let in and those added by phone number, and not
 * those who have been removed. Organisations are meant to have 20 to 50.
 * @property maxBookingsPerDay How many bookings an organisation can make in 24 hours, counting ones that were cancelled. One that is being made in
 * several slots is that many. It is a limit on how fast the database can be filled, not on how many an organisation can have.
 * @property deletionGraceDays How many days an organisation that an admin has deleted can be restored for, before it is deleted for good.
 */
class TenantLimits(
    val maxTenantsPerUser: Int = 3,
    val maxActiveInvites: Int = 20,
    val maxTeams: Int = 50,
    val maxFacilities: Int = 100,
    val maxMembers: Int = 500,
    val maxBookingsPerDay: Int = 1000,
    val deletionGraceDays: Int = 30,
) {
    companion object {
        fun from(config: Configuration): TenantLimits {
            val s = config.section("Limits")
            val d = TenantLimits()
            return TenantLimits(
                s.getInt("MaxTenantsPerUser", d.maxTenantsPerUser),
                s.getInt("MaxActiveInvites", d.maxActiveInvites),
                s.getInt("MaxUnits", d.maxTeams),
                s.getInt("MaxFacilities", d.maxFacilities),
                s.getInt("MaxMembers", d.maxMembers),
                s.getInt("MaxBookingsPerDay", d.maxBookingsPerDay),
                s.getInt("DeletionGraceDays", d.deletionGraceDays),
            )
        }
    }
}

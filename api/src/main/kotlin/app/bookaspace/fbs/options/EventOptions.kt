package app.bookaspace.fbs.options

/**
 * @property enabled Whether events are published at all. Off when bookings are in the database, which tells people about
 * them through the outbox, inside the same transaction, instead. Goes with the events. The application turns them off.
 */
class EventOptions(val enabled: Boolean = true)

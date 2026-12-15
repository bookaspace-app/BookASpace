package app.bookaspace.fbs.repository

import app.bookaspace.fbs.entities.Entity
import app.bookaspace.fbs.entities.Facility
import app.bookaspace.fbs.entities.NominalRoll
import app.bookaspace.fbs.entities.Otp
import app.bookaspace.fbs.entities.User

/**
 * The legacy stores, which the phone number sign-in's endpoints read and write. They have no query language: they list, and what is wanted is
 * picked from the list with a predicate (the C# took an expression and compiled it, to do just that).
 */
interface Repository<T : Entity> {
    suspend fun getList(): List<T>

    /** The one that matches, or null. More than one is an error, as C#'s `SingleOrDefault`. */
    suspend fun find(predicate: (T) -> Boolean): T?

    /** The one that matches. None, or more than one, is an error, as C#'s `Single`. */
    suspend fun get(predicate: (T) -> Boolean): T

    suspend fun insert(entity: T): T

    suspend fun update(entity: T): T

    suspend fun delete(predicate: (T) -> Boolean)
}

interface FacilityRepository : Repository<Facility>

interface NominalRollRepository : Repository<NominalRoll>

interface OtpRepository : Repository<Otp>

interface UserRepository : Repository<User> {
    /** Users by phone number, for looking up the users behind many bookings at once. */
    suspend fun getByPhone(): Map<String, User>
}

/** C#'s `SingleOrDefault`. */
internal fun <T> List<T>.singleMatchOrNull(predicate: (T) -> Boolean): T? {
    val matches = filter(predicate)
    if (matches.size > 1) throw IllegalStateException("Sequence contains more than one matching element")
    return matches.firstOrNull()
}

/** C#'s `Single`. */
internal fun <T> List<T>.singleMatch(predicate: (T) -> Boolean): T =
    singleMatchOrNull(predicate) ?: throw NoSuchElementException("Sequence contains no matching element")

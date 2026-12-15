package app.bookaspace.fbs.data

/**
 * An enum that is stored as the integer it has in the C# enum, in an `int` column. The database holds [value]; it never
 * holds the name or the position, so the order of the members can change without the stored data meaning something else.
 *
 * Bind one in a statement as it is (`db.execute("UPDATE Tenant SET Status = ?", TenantStatus.Suspended)`), and read one with
 * [Row.intEnum].
 */
interface IntEnum {
    val value: Int
}

/** The member of [E] with this stored [value], or an error if there is none: a value that nothing knows is not to be guessed at. */
inline fun <reified E> intEnumOf(value: Int): E where E : Enum<E>, E : IntEnum =
    enumValues<E>().firstOrNull { it.value == value }
        ?: throw IllegalStateException("${E::class.simpleName} has no member with the stored value $value.")

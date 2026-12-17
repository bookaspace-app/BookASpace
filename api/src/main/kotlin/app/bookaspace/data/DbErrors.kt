package app.bookaspace.data

/**
 * Whether it is the database refusing a row because a unique index already has one like it.
 *
 * This goes by the word "Duplicate" in the message (`Duplicate entry 'x' for key 'ux_...'`) anywhere in the exception or what caused it, in any case, rather than by an error code.
 */
fun Throwable.isDuplicate(): Boolean = generateSequence(this) { it.cause }.any { it.message?.contains("Duplicate", ignoreCase = true) == true }

package app.bookaspace.fbs.data

/**
 * Phone numbers are stored in E.164 form, such as +6591234567. The endpoints of the phone number sign-in
 * still speak the form the previous version kept them in, without the plus, until they are removed.
 */
object PhoneNumbers {
    /** From the form the API uses, 6591234567, to the form that is stored. */
    fun toStored(phone: String?): String? = digits(phone).let { if (it.isEmpty()) null else "+$it" }

    /** From the form that is stored to the form the API uses. */
    fun toApi(stored: String?): String? = digits(stored).let { if (it.isEmpty()) null else it }

    // ASCII digits only: Char.isDigit would take the digits of other scripts, as char.IsAsciiDigit does not
    private fun digits(phone: String?): String = (phone ?: "").filter { it in '0'..'9' }
}

package app.bookaspace.tenancy

object MemberPhones {
    /**
     * A phone number as it is stored (E.164, such as +6591234567), from what somebody typed, or null if it isn't
     * a phone number. With a plus, or 00, it is taken as it is; without, it is in the organisation's country.
     */
    fun normalize(input: String?, defaultCountryCode: String): String? {
        val typed = input?.trim()
        if (typed.isNullOrEmpty() || !typed.all { it in '0'..'9' || it == ' ' || it == '-' || it == '(' || it == ')' || it == '+' }) return null
        if (typed.count { it == '+' } > 1 || (typed.contains('+') && typed[0] != '+')) return null
        val digits = typed.filter { it in '0'..'9' }
        val international =
            if (typed[0] == '+') {
                digits
            } else if (typed.startsWith("00")) {
                digits.substring(2)
            } else {
                defaultCountryCode + digits.trimStart('0')
            }
        return if (international.length in 7..15) "+$international" else null
    }
}

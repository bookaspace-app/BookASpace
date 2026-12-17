package app.bookaspace.fbs.data

import app.bookaspace.fbs.data.legacy.*
import app.bookaspace.fbs.data.entities.Tenant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PhoneNumbersTests {
    @Test
    fun `The stored form has a plus and the API form has none`() {
        assertEquals("+6591234567", PhoneNumbers.toStored("6591234567"))
        assertEquals("+6591234567", PhoneNumbers.toStored("+65 9123-4567"))
        assertEquals("6591234567", PhoneNumbers.toApi("+6591234567"))
        assertEquals("6591234567", PhoneNumbers.toApi("6591234567"))
    }

    @Test
    fun `Nothing that is a digit is no number`() {
        assertNull(PhoneNumbers.toStored(null))
        assertNull(PhoneNumbers.toStored(""))
        assertNull(PhoneNumbers.toStored("abc"))
        assertNull(PhoneNumbers.toApi(null))
        assertNull(PhoneNumbers.toApi("+"))
    }

    @Test
    fun `Only the digits of ASCII are digits`() {
        assertEquals("+65", PhoneNumbers.toStored("٦٥ 65"))
    }
}

class TenantTimeZoneTests {
    private fun tenant(zone: String) = Tenant(UUID.randomUUID(), "s", "n", timeZone = zone)

    @Test
    fun `The zone of the tenant is used`() {
        assertEquals(ZoneId.of("Asia/Singapore"), TenantTimeZone.of(tenant("Asia/Singapore")))
        assertEquals(ZoneId.of("Europe/London"), TenantTimeZone.of(tenant("Europe/London")))
    }

    @Test
    fun `A zone that is not known is UTC and does not stop anything`() {
        assertEquals(ZoneOffset.UTC, TenantTimeZone.of(tenant("Mars/Olympus_Mons")))
        assertEquals(ZoneOffset.UTC, TenantTimeZone.of(tenant("")))
    }
}

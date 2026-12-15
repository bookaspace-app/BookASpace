package app.bookaspace.fbs.endpoints

import app.bookaspace.fbs.endpoints.auth.SCrypt
import kotlin.test.Test
import kotlin.test.assertEquals

/** The hash the login codes are kept as has to be the one BouncyCastle made, so it is checked against the vectors of RFC 7914. */
class SCryptTests {
    @OptIn(ExperimentalStdlibApi::class)
    private fun hex(bytes: ByteArray) = bytes.toHexString()

    @Test
    fun `The empty password and salt`() {
        assertEquals(
            "77d6576238657b203b19ca42c18a0497f16b4844e3074ae8dfdffa3fede21442fcd0069ded0948f8326a753a0fc81f17e8d3e0fb2e0d3628cf35e20c38d18906",
            hex(SCrypt.generate(ByteArray(0), ByteArray(0), 16, 1, 1, 64)),
        )
    }

    @Test
    fun `password and NaCl`() {
        assertEquals(
            "fdbabe1c9d3472007856e7190d01e9fe7c6ad7cbc8237830e77376634b3731622eaf30d92e22a3886ff109279d9830dac727afb94a83ee6d8360cbdfa2cc0640",
            hex(SCrypt.generate("password".toByteArray(), "NaCl".toByteArray(), 1024, 8, 16, 64)),
        )
    }

    @Test
    fun `The parameters of the login codes are those of Node's scryptSync`() {
        // scryptSync('123456', '6591234567', 64) in Node, whose defaults are N=16384, r=8, p=1
        assertEquals(
            "e29bda64769b6ae865190fdd3d381e1e7af657a66681c784d1607b2e282b6aa0e1ca4aa2413db32f17e103976b00cc2909f555493d9e29e83d4fad9ceeabc864",
            hex(SCrypt.login("123456".toByteArray(), "6591234567".toByteArray())),
        )
    }
}

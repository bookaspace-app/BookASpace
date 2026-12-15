package app.bookaspace.fbs.migrator

import app.bookaspace.fbs.testing.UnrunTests
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every `@Test` method of this module returns `void`, because JUnit does not run one that returns a value (see [UnrunTests]). */
class NoUnrunTestsTests {
    @Test
    fun `No test method returns a value`() {
        val result = UnrunTests.scan(NoUnrunTestsTests::class.java)

        assertTrue(result.testMethods > 10, "Only ${result.testMethods} test methods were found: the scan is not looking at the test classes")
        assertEquals(emptyList(), result.offenders, "These tests are never run by JUnit:")
    }
}

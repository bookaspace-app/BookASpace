package app.bookaspace.fbs.testing

import org.junit.platform.launcher.LauncherSession
import org.junit.platform.launcher.LauncherSessionListener

/**
 * Drops the databases the tests made, and stops the TiDB container, when the whole run has finished: the equivalent of
 * the C# `[After(TestSession)]` hook. Registered with the JUnit platform through `META-INF/services`, so a project that
 * has these test fixtures needs to do nothing.
 */
class TestDatabaseSessionListener : LauncherSessionListener {
    override fun launcherSessionClosed(session: LauncherSession) {
        TestDatabase.shutdown()
    }
}

package sh.zeron.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.zeron_core.CoreException

class RewindSheetTest {
    @Test
    fun theComputersRefusalsAreSaidPlainly() {
        assertEquals("Stop this chat first, then go back.", rewindError(CoreException.HostException("Stop this chat before going back")))
        assertTrue("try again" in rewindError(CoreException.HostException("The files changed since you looked")))
        assertTrue("same folder" in rewindError(CoreException.HostException("“Fix” is working in the same folder. Wait for it before restoring files.")))
        assertTrue("Update Zeron" in rewindError(CoreException.Unsupported("PreviewRewind on mac")))
        assertTrue("Can't reach" in rewindError(CoreException.HostUnavailable("mac")))
    }

    @Test
    fun oneMessageIsNotCounted() {
        assertTrue(rewindSays(1).startsWith("This message is removed"))
        assertTrue("4 messages in all" in rewindSays(4))
    }
}

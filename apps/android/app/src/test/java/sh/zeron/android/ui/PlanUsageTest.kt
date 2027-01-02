package sh.zeron.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.zeron_core.DeviceAccountInfo
import uniffi.zeron_core.UsageWindowInfo

class PlanUsageTest {
    private fun login(id: String, harness: String, used: Float?, active: Boolean = true, error: String? = null, email: String = "me@example.com") =
        DeviceAccountInfo(
            id = id, harness = harness, email = email, displayName = null, planLabel = null, active = active, switchable = true,
            apiKey = false, organization = null, provider = null,
            usage = listOfNotNull(used?.let { UsageWindowInfo("Week", it, null) }), usageError = error,
        )

    @Test
    fun claudeComesFirstAndUnusedLoginsAreLeftOut() {
        val plans = planUsage(
            listOf(listOf(login("d", "droid", 0.5f), login("old", "claude-code", 1f, active = false), login("c", "claude-code", 0.2f), login("x", "codex", null))),
        )
        assertEquals(listOf("c", "d"), plans.map { it.id })
    }

    @Test
    fun aPlanOnTwoComputersIsListedOnceWithItsNumbers() {
        val plans = planUsage(listOf(listOf(login("server", "droid", null, error = "Session expired")), listOf(login("pc", "droid", 0.5f))))
        assertEquals(listOf("pc"), plans.map { it.id })
        val two = planUsage(listOf(listOf(login("a", "droid", 0.1f)), listOf(login("b", "droid", 0.5f, email = "other@example.com"))))
        assertEquals(2, two.size)
    }
}

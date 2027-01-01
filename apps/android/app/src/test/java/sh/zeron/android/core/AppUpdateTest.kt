package sh.zeron.android.core

import org.junit.Assert.assertEquals
import org.junit.Test

class AppUpdateTest {
    @Test
    fun onlyAHigherReleaseIsNewer() {
        val cases = mapOf(
            ("0.3.4001" to "0.3.40") to true,
            ("0.3.4101" to "0.3.4099") to true,
            ("0.4.1" to "0.3.4101") to true,
            ("0.3.4001" to "0.3.4001") to false,
            ("0.3.4001" to "0.3.4002") to false,
            ("nonsense" to "0.3.4002") to false,
            ("0.3" to "0.2.1") to false,
        )
        for ((pair, expected) in cases) assertEquals(pair.toString(), expected, AppUpdate.isNewer(pair.first, pair.second))
    }
}

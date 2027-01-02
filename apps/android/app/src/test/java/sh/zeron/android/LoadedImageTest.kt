package sh.zeron.android

import org.junit.Assert.assertEquals
import org.junit.Test
import sh.zeron.android.transcript.LoadedImage

class LoadedImageTest {
    @Test
    fun largePicturesAreDecodedSmaller() {
        assertEquals(1, LoadedImage.sampleFor(1080, 2400))
        assertEquals(2, LoadedImage.sampleFor(3440, 1440))
        assertEquals(4, LoadedImage.sampleFor(8000, 6000))
    }
}

package dev.livelydesk.ferric

import dev.livelydesk.ferric.util.ArtworkUrls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtworkUrlsTest {
    private val base = "https://lh3.googleusercontent.com/abc123XYZ"

    @Test
    fun smallThumbnailsUseLightBucket() {
        assertEquals("$base=w226-h226-l90-rj", ArtworkUrls.forTarget("$base=w300-h300-l90-rj", 148))
    }

    @Test
    fun largeSurfacesUseHdBucket() {
        assertEquals("$base=w800-h800-l90-rj", ArtworkUrls.forTarget("$base=w300-h300-l90-rj", 760))
        assertEquals("$base=w1200-h1200-l90-rj", ArtworkUrls.forTarget("$base=w300-h300-l90-rj", 1080))
    }

    @Test
    fun oversizedRequestsClampToLargestBucket() {
        assertEquals("$base=w1200-h1200-l90-rj", ArtworkUrls.forTarget("$base=w60-h60-l90-rj", 4000))
    }

    @Test
    fun urlWithoutSizeSuffixGetsBucket() {
        assertEquals("$base=w544-h544-l90-rj", ArtworkUrls.forTarget(base, 500))
    }

    @Test
    fun nonGoogleHostsAndBlankStayUntouched() {
        val spotify = "https://i.scdn.co/image/ab67616d0000b273"
        assertEquals(spotify, ArtworkUrls.forTarget(spotify, 800))
        assertEquals("", ArtworkUrls.forTarget("", 800))
        assertNull(ArtworkUrls.forTarget(null, 800))
    }

    @Test
    fun ytimgUpgradesMqdefaultForLargerTargetsOnly() {
        val mq = "https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg"
        assertEquals(mq, ArtworkUrls.forTarget(mq, 128))
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            ArtworkUrls.forTarget(mq, 240),
        )
        val maxres = "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg"
        assertEquals(maxres, ArtworkUrls.forTarget(maxres, 1080))
    }
}

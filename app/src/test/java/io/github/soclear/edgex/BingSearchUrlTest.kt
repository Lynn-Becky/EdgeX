package io.github.soclear.edgex

import io.github.soclear.edgex.hook.internationalBingSearchUrl
import io.github.soclear.edgex.hook.shouldRestoreOriginalBingSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BingSearchUrlTest {
    @Test fun generatedAndKeywordSearchesPreserveRawQueryAndFragment() {
        val original = "https://CN.BING.COM/search?form=EDGE&q=%E4%B8%AD+A%2BB&x=%26#part"
        val expected = original.replace("CN.BING.COM", "www.bing.com")
        for (transition in listOf(5, 9, 10, 0x02000005)) {
            assertEquals(expected, internationalBingSearchUrl(original, transition))
        }
        assertNull(internationalBingSearchUrl(expected, 5))
    }

    @Test fun edgeBingSearchWithOnlyFromAddressBarFlagIsRewritten() {
        assertEquals(
            "https://www.bing.com/search?q=test&form=EDGE",
            internationalBingSearchUrl("https://cn.bing.com/search?q=test&form=EDGE", 0x02000000),
        )
        assertNull(internationalBingSearchUrl("https://cn.bing.com/", 0x02000000))
    }

    @Test fun leavesExplicitUrlsLinksAndUnrelatedDestinationsAlone() {
        val url = "https://cn.bing.com/search?q=test"
        for (transition in listOf(0, 1, 2, 6, 7, 8, 0x02000001, 0x42000000)) {
            assertNull(internationalBingSearchUrl(url, transition))
        }
        for (other in listOf(
            "https://cn.bing.com/",
            "https://cn.bing.com/images/search?q=test",
            "https://cn.bing.com/search?form=EDGE&q=",
            "https://cn.bing.com/search?notq=test",
            "https://cn.bing.com/search?q=%ZZ",
            "https://cn.bing.com.evil.example/search?q=test",
            "https://cn.bing.com@elsewhere.example/search?q=test",
            "https://user@cn.bing.com/search?q=test",
            "https://cn.bing.com:444/search?q=test",
            "http://cn.bing.com/search?q=test",
        )) assertNull(internationalBingSearchUrl(other, 5))
    }

    @Test fun finalNavigationRestoresOnlyTheOriginalEquivalentWwwSearch() {
        val original = "https://www.bing.com/search?q=%E4%B8%AD&setmkt=zh-CN#part"
        val rewritten = original.replace("www.bing.com", "cn.bing.com")
        assertTrue(shouldRestoreOriginalBingSearch(original, rewritten))
        assertFalse(shouldRestoreOriginalBingSearch(original, original))
        assertFalse(shouldRestoreOriginalBingSearch(original, rewritten.replace("zh-CN", "en-US")))
        assertFalse(shouldRestoreOriginalBingSearch(original, rewritten.substringBefore('#')))
        assertFalse(shouldRestoreOriginalBingSearch(rewritten, rewritten))
        assertFalse(shouldRestoreOriginalBingSearch(
            "https://www.bing.com/", "https://cn.bing.com/",
        ))
    }
}


package io.github.soclear.edgex

import io.github.soclear.edgex.hook.internationalBingSearchUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test fun leavesExplicitUrlsLinksAndUnrelatedDestinationsAlone() {
        val url = "https://cn.bing.com/search?q=test"
        for (transition in listOf(0, 1, 2, 6, 7, 8)) {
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
}

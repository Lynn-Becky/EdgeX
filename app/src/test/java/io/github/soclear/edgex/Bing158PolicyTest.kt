package io.github.soclear.edgex

import io.github.soclear.edgex.hook.Bing158Policy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Bing158PolicyTest {
    private val www = "https://www.bing.com"
    private val cn = "https://cn.bing.com"
    private val search = "/search?q=unit%2Btest&setmkt=zh-CN"
    private fun restored(a: String, b: String = a) {
        assertEquals(www + b, Bing158Policy.restore(www + a, cn + b))
    }

    @Test fun keepsRawOutgoingUrl() {
        restored("/")
        restored("", "/?PC=EDGE")
        restored(search)
        restored(search, "$search&PC=EMMX")
        restored("$search&PC=", "$search&PC=EMMX")
        restored("$search&FORM=old&x=1#T", "$search&x=1&PC=EMMX&form=New#T")
        restored("$search&PC=old&FORM=one", "$search&PC=old&form=two")
        restored("/search?q=www.bing.com%26q%3D1+%23#cn.bing.com")
    }

    @Test fun rejectsQueryOrFragmentChanges() {
        for (bad in listOf(
            search.replace("2B", "2b"), search.replace("2B", "20"),
            search.replace("unit", "other"), search.replace("zh-CN", "en-US"),
            "/search?setmkt=zh-CN&q=unit%2Btest", "$search#new", "$search&x=1",
            "$search&PC=x&PC=y", "$search&form=1&FORM=2", "$search&q=other",
            "$search&Q=other", "$search&%71=other", "$search&PC=%26q%3D1",
            "$search&PC=EMMX&form=x&x=1", "/images$search",
        )) assertNull(bad, Bing158Policy.restore(www + search, cn + bad))
        assertNull(Bing158Policy.restore("$www$search&PC=a", "$cn$search&PC=b"))
        assertNull(Bing158Policy.restore("$www$search#T", "$cn$search#t"))
    }

    @Test fun rejectsNonBingAndAmbiguousOrigins() {
        for (bad in listOf(
            "http://www.bing.com", "https://www.bing.com.evil", "https://www.bing.com@evil",
            "https://x@www.bing.com", "https://www.bing.com:444", "https://bing.com",
            cn, "https://www.bing.com\\@evil", "https://www.bing.com.",
        )) assertNull(Bing158Policy.restore(bad + search, cn + search))
        for (path in listOf("/account", "/search", "/search?q=", "/search?q=a&q=a",
            "/search?q=a&%71=b", "/search?q=bad%X", "/search?Q=text", "/?q=text")) {
            assertNull(Bing158Policy.restore(www + path, cn + path))
        }
        assertNull(Bing158Policy.restore(www + search, "https://cn.bing.com.evil$search"))
        assertNull(Bing158Policy.restore(www + search, www + search))
    }

    @Test fun requiresPositiveSearchEvidenceForCnInput() {
        val headers = emptyMap<String, String>()
        for (t in listOf(5, 9, 10, 0x02000000, 0x02000005)) {
            assertEquals(www + search, Bing158Policy.generated(cn + search, t, true, headers, null))
            assertNull(Bing158Policy.generated(cn + search, t, false, headers, null))
        }
        for (t in listOf(0, 1, 2, 0x02000001, 0x03000000)) {
            assertNull(Bing158Policy.generated(cn + search, t, true, headers, null))
        }
        assertNull(Bing158Policy.generated("$cn/", 5, true, headers, null))
        assertNull(Bing158Policy.generated(cn + search, 5, true, null, null))
        assertNull(Bing158Policy.generated(cn + search, 5, true, mapOf("X" to "fake"), null))
        assertNull(Bing158Policy.generated(cn + search, 5, true, headers, byteArrayOf(1)))
    }
}

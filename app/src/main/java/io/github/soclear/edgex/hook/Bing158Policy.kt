package io.github.soclear.edgex.hook

import java.net.URI
import java.net.URISyntaxException

/** Policy for the verified 158.0.4370.61 Java navigation path only. */
internal object Bing158Policy {
    private const val WWW = "www.bing.com"
    private const val CN = "cn.bing.com"
    private val pc = Regex("PC=[a-zA-Z0-9._-]{1,128}")
    private val form = Regex("form=[a-zA-Z0-9._-]{1,128}")

    private class Page(val path: String, val fields: List<String>, val fragment: String?)

    private fun parse(url: String, host: String): Page? {
        if (url.length > 16384 || !url.startsWith("https://$host", true)) return null
        val uri = try { URI(url) } catch (_: URISyntaxException) { return null }
        if (!host.equals(uri.rawAuthority, true)) return null
        val path = uri.rawPath.ifEmpty { "/" }
        if (path != "/" && path != "/search") return null
        val fields = uri.rawQuery?.split('&').orEmpty()
        val names = fields.map { it.substringBefore('=') }
        if (names.any { it.isEmpty() || '%' in it || '+' in it } ||
            names.count { it.equals("pc", true) } > 1 ||
            names.count { it.equals("form", true) } > 1) return null
        if (path == "/search") {
            val q = fields.singleOrNull { it.substringBefore('=').equals("q", true) } ?: return null
            if (!q.startsWith("q=") || q.length <= 2) return null
        } else if (names.any { it.equals("q", true) }) return null
        return Page(path, fields, uri.rawFragment)
    }

    fun original(url: String?): String? = url?.takeIf { parse(it, WWW) != null }

    // v3b.a can append PC or fill an empty one, but never changes a non-empty PC.
    private fun sameOrAddedPc(before: List<String>, after: List<String>): Boolean {
        if (before == after) return true
        val index = before.indexOfFirst { it.startsWith("pc=", true) }
        if (index < 0) {
            return after.size == before.size + 1 && pc.matches(after.last()) && after.dropLast(1) == before
        }
        return before[index].length == 3 && before.size == after.size && pc.matches(after[index]) &&
            before.indices.all { it == index || before[it] == after[it] }
    }

    /** Only v3b.a / v3b.f decorations may differ. Never decode or rebuild the destination. */
    fun restore(before: String, outgoing: String): String? {
        val from = parse(before, WWW) ?: return null
        val to = parse(outgoing, CN) ?: return null
        if (from.path != to.path || from.fragment != to.fragment) return null
        if (!sameOrAddedPc(from.fields, to.fields)) {
            // v3b.f replaces a partner's form value and moves it to the very end.
            if (!form.matches(to.fields.lastOrNull() ?: return null)) return null
            val rest = from.fields.filterNot { it.startsWith("form=", true) }
            if (!sameOrAddedPc(rest, to.fields.dropLast(1))) return null
        }
        return outgoing.replaceRange(8, 8 + CN.length, WWW)
    }

    /** A transition alone is ambiguous. Require the matching search suggestion as well. */
    fun generated(
        url: String, transition: Int, searchMatch: Boolean, headers: Map<*, *>?, body: ByteArray?,
    ): String? {
        if (!searchMatch || headers == null || headers.isNotEmpty() || body != null) return null
        if (transition != 0x02000000 && (transition and 0xff) !in listOf(5, 9, 10)) return null
        if (parse(url, CN)?.path != "/search") return null
        return url.replaceRange(8, 8 + CN.length, WWW)
    }
}

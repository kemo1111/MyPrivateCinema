package com.example

/** Dean Edwards p,a,c,k,e,d unpacker. A low-level helper shared by the Cima Club chain; MyCima keeps its own copy in MyCimaServers. */
object PackedJs {
    /** Unpack a Dean Edwards packed eval(...) block, or null when there
     * is none or it cannot be parsed. The packer args (base, count,
     * keys) are read from the page itself - never hardcoded: the live
     * okstream page uses base 36 and 388 keys (verified 2026-11-28,
     * Ebenezer and The Hunchback Soul of Paris); other pages may
     * differ. The standard packer form is:
     *   eval(function(p,a,c,k,e,d){...}('PAYLOAD',BASE,COUNT,'K...'.split('|')))
     * (okstream passes no trailing ,0,{} args). */
    fun unpackPackedJs(html: String): String? {
        val evalAt = html.indexOf("eval(function(p,a,c,k,e,d)")
        if (evalAt < 0) return null
        // The decoder body ends at the first }(' after the eval - the
        // body itself has no }(' in it. If that call does not parse
        // (a variant decoder body), try the next }('.
        var searchFrom = evalAt
        while (true) {
            val callAt = html.indexOf("}('", searchFrom)
            if (callAt < 0) return null
            // "}('" is 3 chars: '}' at callAt, '(' at +1, the opening
            // quote of the payload at +2.
            val parsed = parsePackedCall(html, callAt + 2)
            if (parsed != null) return unpackParsed(parsed)
            searchFrom = callAt + 3
        }
    }

    private data class PackedCall(
        val payload: String,
        val base: Int,
        val count: Int,
        val keys: List<String>
    )

    /** Parse one packed call starting just after "}('": a JS string
     * payload, then ,BASE,COUNT,'KEYS'. Null on any mismatch. */
    private fun parsePackedCall(html: String, start: Int): PackedCall? {
        val payload = readJsString(html, start) ?: return null
        var i = payload.second
        if (i >= html.length || html[i] != ',') return null
        i++
        val baseEnd = html.indexOf(',', i)
        if (baseEnd < 0) return null
        val base = html.substring(i, baseEnd).trim().toIntOrNull() ?: return null
        i = baseEnd + 1
        val countEnd = html.indexOf(',', i)
        if (countEnd < 0) return null
        val count = html.substring(i, countEnd).trim().toIntOrNull() ?: return null
        i = countEnd + 1
        if (i >= html.length || html[i] != '\'') return null
        val keysPart = readJsString(html, i) ?: return null
        if (base !in 2..62 || count <= 0) return null
        return PackedCall(payload.first, base, count, unescapeJs(keysPart.first).split("|"))
    }

    /** The packer loop: while(c--) if(k[c]) p = p.replace(/\b<c in
     * base a>\b/g, k[c]) - indices run count-1 down to 0, empty keys
     * are skipped. The lambda replacement is used so a '$' in a key
     * value is never treated as a group reference. */
    private fun unpackParsed(call: PackedCall): String {
        var p = unescapeJs(call.payload)
        var c = call.count
        while (c > 0) {
            c--
            if (c < call.keys.size && call.keys[c].isNotEmpty()) {
                val key = c.toPackerBase(call.base)
                p = p.replace(Regex("\\b" + Regex.escape(key) + "\\b")) { call.keys[c] }
            }
        }
        return p
    }

    /** Read a single-quoted JS string literal starting at [start]
     * (which must point at the opening quote). Returns (raw content
     * including escapes, index just after the closing quote), or null
     * when the string never closes. */
    private fun readJsString(s: String, start: Int): Pair<String, Int>? {
        if (start >= s.length || s[start] != '\'') return null
        val sb = StringBuilder()
        var i = start + 1
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                sb.append(ch)
                sb.append(s[i + 1])
                i += 2
                continue
            }
            if (ch == '\'') return sb.toString() to (i + 1)
            sb.append(ch)
            i++
        }
        return null
    }

    /** Undo JS string-literal escapes in a payload/keys string:
     * \' -> ' first, then \\ -> \ (in that order). */
    private fun unescapeJs(s: String): String =
        s.replace("\\'", "'").replace("\\\\", "\\")

    /** Number.toString(radix) for the packer: positional conversion
     * with the packer alphabet 0-9a-zA-Z, valid for radix 2..62
     * (the live pages use 36; the full packer variant uses 62). */
    private fun Int.toPackerBase(base: Int): String {
        if (this == 0) return "0"
        val digits = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
        var n = this
        val sb = StringBuilder()
        while (n > 0) {
            sb.append(digits[n % base])
            n /= base
        }
        return sb.reverse().toString()
    }
}

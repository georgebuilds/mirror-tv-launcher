package com.georgebuilds.tvhome.core

/** A small JSON writer for server responses and canonical profiles. */
object JsonText {
    /** JSON that is already encoded and is embedded as it is. */
    class Raw(val json: String)

    fun encode(value: Any?): String = buildString { write(this, value, null) }

    internal fun encodeProfile(value: Map<String, Any?>): String = buildString { write(this, value, 0) }

    private fun line(out: StringBuilder, depth: Int?) {
        if (depth != null) {
            out.append('\n')
            repeat(depth) { out.append("  ") }
        }
    }

    private fun write(out: StringBuilder, value: Any?, depth: Int?) {
        when (value) {
            null -> out.append("null")
            is Boolean, is Int, is Long -> out.append(value)
            is String -> quote(out, value, depth)
            is Raw -> out.append(value.json)
            is Map<*, *> -> {
                val childDepth = depth?.plus(1)
                out.append('{')
                var first = true
                for ((key, entry) in value) {
                    if (!first) out.append(',')
                    first = false
                    line(out, childDepth)
                    quote(out, key.toString(), depth)
                    out.append(':')
                    if (depth != null) out.append(' ')
                    write(out, entry, childDepth)
                }
                if (!first) line(out, depth)
                out.append('}')
            }
            is Iterable<*> -> {
                val childDepth = depth?.plus(1)
                out.append('[')
                var first = true
                for (entry in value) {
                    if (!first) out.append(',')
                    first = false
                    line(out, childDepth)
                    write(out, entry, childDepth)
                }
                if (!first) line(out, depth)
                out.append(']')
            }
            else -> throw IllegalArgumentException("Unsupported JSON value.")
        }
    }

    private fun quote(out: StringBuilder, text: String, depth: Int?) {
        if (depth != null) {
            quoteProfile(out, text)
            return
        }
        out.append('"')
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '"' || ch == '\\') {
                out.append('\\').append(ch)
            } else if (ch.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                out.append(ch).append(text[++i])
            } else if (mustEscape(ch)) {
                out.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
            } else {
                out.append(ch)
            }
            i++
        }
        out.append('"')
    }

    private fun mustEscape(ch: Char): Boolean =
        Character.isISOControl(ch) || ch.isSurrogate() || ch == ' ' || ch == ' '

    // Match the escaping shipped by the platform profile exporter, including solidus escapes.
    private fun quoteProfile(out: StringBuilder, text: String) {
        out.append('"')
        for (ch in text) {
            when (ch) {
                '"', '\\', '/' -> out.append('\\').append(ch)
                '\b' -> out.append("\\b")
                '\t' -> out.append("\\t")
                '\n' -> out.append("\\n")
                '\u000c' -> out.append("\\f")
                '\r' -> out.append("\\r")
                else -> if (ch < ' ') {
                    out.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    out.append(ch)
                }
            }
        }
        out.append('"')
    }
}

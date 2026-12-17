package com.georgebuilds.tvhome.core

/** A small JSON writer for server responses. Core does not parse JSON. */
object JsonText {
    /** JSON that is already encoded and is embedded as it is. */
    class Raw(val json: String)

    fun encode(value: Any?): String = StringBuilder().also { write(it, value) }.toString()

    private fun write(out: StringBuilder, value: Any?) {
        when (value) {
            null -> out.append("null")
            is Boolean, is Int, is Long -> out.append(value)
            is String -> quote(out, value)
            is Raw -> out.append(value.json)
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((key, entry) in value) {
                    if (!first) out.append(',')
                    first = false
                    quote(out, key.toString())
                    out.append(':')
                    write(out, entry)
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                var first = true
                for (entry in value) {
                    if (!first) out.append(',')
                    first = false
                    write(out, entry)
                }
                out.append(']')
            }
            else -> throw IllegalArgumentException("Unsupported JSON value.")
        }
    }

    private fun quote(out: StringBuilder, text: String) {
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
}

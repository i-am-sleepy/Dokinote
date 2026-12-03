package app.dokinote.annot

/**
 * Minimal JSON for the sidecar files (pure Kotlin, so the model module needs no library).
 * Values: Map<String, Any?> (insertion ordered), List<Any?>, String, Long, Double, Boolean, null.
 * Unknown fields survive a read/write round trip because records keep the leftover map verbatim.
 */
object Json {
    class JsonException(message: String) : Exception(message)

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.skipWs()
        val v = p.value(0)
        p.skipWs()
        if (!p.atEnd()) throw JsonException("Unexpected data after the value at ${p.pos}")
        return v
    }

    @Suppress("UNCHECKED_CAST")
    fun parseObject(text: String): Map<String, Any?> =
        parse(text) as? Map<String, Any?> ?: throw JsonException("Expected a JSON object")

    fun write(value: Any?, pretty: Boolean = true): String {
        val sb = StringBuilder()
        put(sb, value, pretty, 0)
        if (pretty) sb.append('\n')
        return sb.toString()
    }

    private fun put(sb: StringBuilder, v: Any?, pretty: Boolean, depth: Int) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(v)
            is Int, is Long, is Short, is Byte -> sb.append((v as Number).toLong())
            is Float -> if (v.isNaN() || v.isInfinite()) sb.append("null") else sb.append(v.toString())
            is Double -> if (v.isNaN() || v.isInfinite()) sb.append("null") else sb.append(v.toString())
            is String -> str(sb, v)
            is Map<*, *> -> {
                if (v.isEmpty()) {
                    sb.append("{}")
                    return
                }
                sb.append('{')
                var first = true
                for ((k, x) in v) {
                    if (!first) sb.append(',')
                    first = false
                    if (pretty) indent(sb, depth + 1)
                    str(sb, k.toString())
                    sb.append(if (pretty) ": " else ":")
                    put(sb, x, pretty, depth + 1)
                }
                if (pretty) indent(sb, depth)
                sb.append('}')
            }
            is List<*> -> {
                if (v.isEmpty()) {
                    sb.append("[]")
                    return
                }
                // Lists of plain values stay on one line (quad coordinates, tags).
                val flat = !pretty || v.all { it !is Map<*, *> && it !is List<*> }
                sb.append('[')
                var first = true
                for (x in v) {
                    if (!first) sb.append(if (flat && pretty) ", " else ",")
                    first = false
                    if (pretty && !flat) indent(sb, depth + 1)
                    put(sb, x, pretty, depth + 1)
                }
                if (pretty && !flat) indent(sb, depth)
                sb.append(']')
            }
            else -> throw JsonException("Cannot write ${v::class.simpleName}")
        }
    }

    private fun indent(sb: StringBuilder, depth: Int) {
        sb.append('\n')
        repeat(depth) { sb.append("  ") }
    }

    private fun str(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> sb.append(c)
            }
        }
        sb.append('"')
    }

    private class Parser(val s: String) {
        var pos = 0

        fun atEnd() = pos >= s.length

        fun skipWs() {
            while (pos < s.length && (s[pos] == ' ' || s[pos] == '\n' || s[pos] == '\r' || s[pos] == '\t')) pos++
            if (pos < s.length && s[pos] == '﻿') {
                pos++
                skipWs()
            }
        }

        fun value(depth: Int): Any? {
            if (depth > 64) throw JsonException("Nested too deeply")
            if (atEnd()) throw JsonException("Unexpected end")
            return when (val c = s[pos]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c in '0'..'9') number() else throw JsonException("Unexpected '$c' at $pos")
            }
        }

        private fun literal(word: String, v: Any?): Any? {
            if (!s.startsWith(word, pos)) throw JsonException("Bad literal at $pos")
            pos += word.length
            return v
        }

        private fun obj(depth: Int): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            pos++
            skipWs()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return m
            }
            while (true) {
                skipWs()
                if (atEnd() || s[pos] != '"') throw JsonException("Expected a key at $pos")
                val k = string()
                skipWs()
                if (atEnd() || s[pos] != ':') throw JsonException("Expected ':' at $pos")
                pos++
                skipWs()
                m[k] = value(depth + 1)
                skipWs()
                if (atEnd()) throw JsonException("Unexpected end")
                if (s[pos] == ',') {
                    pos++
                    continue
                }
                if (s[pos] == '}') {
                    pos++
                    return m
                }
                throw JsonException("Expected ',' or '}' at $pos")
            }
        }

        private fun arr(depth: Int): List<Any?> {
            val l = ArrayList<Any?>()
            pos++
            skipWs()
            if (pos < s.length && s[pos] == ']') {
                pos++
                return l
            }
            while (true) {
                skipWs()
                l.add(value(depth + 1))
                skipWs()
                if (atEnd()) throw JsonException("Unexpected end")
                if (s[pos] == ',') {
                    pos++
                    continue
                }
                if (s[pos] == ']') {
                    pos++
                    return l
                }
                throw JsonException("Expected ',' or ']' at $pos")
            }
        }

        private fun string(): String {
            pos++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) throw JsonException("Unterminated string")
                val c = s[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (atEnd()) throw JsonException("Unterminated escape")
                        when (val e = s[pos++]) {
                            '"', '\\', '/' -> sb.append(e)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw JsonException("Bad \\u escape")
                                sb.append(s.substring(pos, pos + 4).toInt(16).toChar())
                                pos += 4
                            }
                            else -> throw JsonException("Bad escape \\$e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun number(): Any {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && s[pos] in '0'..'9') pos++
            var integral = true
            if (pos < s.length && s[pos] == '.') {
                integral = false
                pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                integral = false
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            val text = s.substring(start, pos)
            if (text == "-" || text.isEmpty()) throw JsonException("Bad number at $start")
            return if (integral) text.toLongOrNull() ?: text.toDouble() else text.toDouble()
        }
    }
}

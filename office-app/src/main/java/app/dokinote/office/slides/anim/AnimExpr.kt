package app.dokinote.office.slides.anim

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** The little formulas animation values contain, such as "0-width/2" or "x+0.1". Variables: x, y, width, height (the shape, as fractions of the slide). */
object AnimExpr {
    fun eval(src: String, vars: Map<String, Double>): Double? = try {
        val p = Parser(src, vars)
        val v = p.expr()
        p.ws()
        if (p.i == src.length) v else null
    } catch (_: Exception) {
        null
    }

    private class Parser(val s: String, val vars: Map<String, Double>) {
        var i = 0

        fun ws() {
            while (i < s.length && s[i] == ' ') i++
        }

        fun expr(): Double {
            var v = term()
            while (true) {
                ws()
                if (i < s.length && s[i] == '+') { i++; v += term() }
                else if (i < s.length && s[i] == '-') { i++; v -= term() }
                else return v
            }
        }

        fun term(): Double {
            var v = factor()
            while (true) {
                ws()
                if (i < s.length && s[i] == '*') { i++; v *= factor() }
                else if (i < s.length && s[i] == '/') { i++; v /= factor() }
                else return v
            }
        }

        fun factor(): Double {
            ws()
            if (s[i] == '-') { i++; return -factor() }
            if (s[i] == '+') { i++; return factor() }
            if (s[i] == '(') {
                i++
                val v = expr()
                ws()
                i++ // ')'
                return v
            }
            if (s[i].isDigit() || s[i] == '.') {
                val st = i
                while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                if (i < s.length && (s[i] == 'e' || s[i] == 'E') && i + 1 < s.length && (s[i + 1].isDigit() || s[i + 1] == '-' || s[i + 1] == '+')) {
                    i += 2
                    while (i < s.length && s[i].isDigit()) i++
                }
                return s.substring(st, i).toDouble()
            }
            val st = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_' || s[i] == '#')) i++
            val name = s.substring(st, i).removePrefix("#")
            ws()
            if (i < s.length && s[i] == '(') {
                i++
                val a = expr()
                ws()
                var b = 0.0
                if (i < s.length && s[i] == ',') { i++; b = expr(); ws() }
                i++ // ')'
                return when (name) {
                    "sin" -> sin(a)
                    "cos" -> cos(a)
                    "abs" -> abs(a)
                    "sqrt" -> sqrt(a)
                    "min" -> min(a, b)
                    "max" -> max(a, b)
                    else -> throw IllegalArgumentException(name)
                }
            }
            return when (name) {
                "pi" -> PI
                else -> vars[name] ?: vars[name.removePrefix("ppt_")] ?: throw IllegalArgumentException(name)
            }
        }
    }
}

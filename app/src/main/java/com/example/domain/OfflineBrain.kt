package com.example.domain

import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.pow

object OfflineBrain {

    fun reply(query: String, why: String): String {
        val s = query.lowercase().trim()
        val tip = when {
            Regex("rate|429|limit|credits|402", RegexOption.IGNORE_CASE).containsMatchIn(why) ->
                "Your OpenRouter key hit a rate or credit limit. Wait a minute and resend, add another key in /key, or pick a free model."
            Regex("key|401|rejected|auth|configured", RegexOption.IGNORE_CASE).containsMatchIn(why) ->
                "No valid OpenRouter API key is ready. Tap the key pill or run /key to paste your OpenRouter API key."
            Regex("reach|network|fetch|connection", RegexOption.IGNORE_CASE).containsMatchIn(why) ->
                "This looks like a connection problem. Check your internet and resend."
            else ->
                "Resend in a moment, or choose another model in tools."
        }
        val foot = "\n\n**Offline brain** · API problem: $why\n$tip"

        val mathMatch = Regex("""[\d(][\d\s+\-*/().%^]*[\d)]""").find(query)
        if (mathMatch != null && Regex("""[+\-*/^%]""").containsMatchIn(mathMatch.value)) {
            val rest = s.replace(mathMatch.value.lowercase(), "")
                .replace(Regex("""what('| i)s|what is|calculate|calc|compute|solve|=|\?|\s"""), "")
            if (rest.length <= 3) {
                val v = evalMath(mathMatch.value)
                if (v.isFinite()) {
                    val formatted = if (abs(v - v.toLong()) < 1e-10) {
                        v.toLong().toString()
                    } else {
                        String.format("%.10f", v).trimEnd('0').trimEnd('.')
                    }
                    return "${mathMatch.value.trim()} = $formatted$foot"
                }
            }
        }

        if (Regex("""^(hi|hello|hey|yo|hola)\b""").containsMatchIn(s)) {
            return "Hello. The online model is unavailable right now, so I am the built-in offline brain. I can do simple math, tell the time, and explain what went wrong.$foot"
        }
        if (Regex("""\b(time|date|today|day)\b""").containsMatchIn(s)) {
            return "Local time: ${DateFormat.getDateTimeInstance().format(Date())}$foot"
        }
        if (Regex("""\b(help|who are you|what can you do)\b""").containsMatchIn(s)) {
            return "I am a small rule-based fallback. Offline I can: do basic math (try `12*(3+4)`), show the current date and time, and explain API errors. Everything else needs OpenRouter (`/key`) or a custom brain (`/brain`).$foot"
        }
        if (Regex("""\b(code|write|create|build|file|app|script|function|html|css|python|javascript|kotlin)\b""").containsMatchIn(s)) {
            return "I cannot write or edit code offline, and I have not touched your folder. Resend once OpenRouter works, or set a custom brain such as a local Ollama model in `/brain`.$foot"
        }
        return "I cannot answer that offline. I only handle simple math, the time, and error explanations. Your message was not lost, so resend it when the API is ready.$foot"
    }

    fun evalMath(src: String): Double {
        val clean = src.replace(Regex("\\s+"), "")
        val tokens = Regex("""\d+\.?\d*|\.\d+|[-+*/^%()]""").findAll(clean).map { it.value }.toList()
        if (tokens.isEmpty() || tokens.joinToString("") != clean) return Double.NaN
        var idx = 0
        fun peek(): String? = tokens.getOrNull(idx)
        fun next(): String? = tokens.getOrNull(idx++)

        lateinit var expr: () -> Double
        lateinit var pow: () -> Double

        fun prim(): Double {
            val x = next() ?: return Double.NaN
            return when (x) {
                "(" -> {
                    val v = expr()
                    if (next() == ")") v else Double.NaN
                }
                "-" -> -pow()
                "+" -> pow()
                else -> x.toDoubleOrNull() ?: Double.NaN
            }
        }

        pow = {
            val base = prim()
            if (peek() == "^") {
                next()
                base.pow(pow())
            } else {
                base
            }
        }

        fun term(): Double {
            var v = pow()
            while (peek() == "*" || peek() == "/" || peek() == "%") {
                val op = next()
                val r = pow()
                v = when (op) {
                    "*" -> v * r
                    "/" -> v / r
                    else -> v % r
                }
            }
            return v
        }

        expr = {
            var v = term()
            while (peek() == "+" || peek() == "-") {
                val op = next()
                val r = term()
                v = if (op == "+") v + r else v - r
            }
            v
        }

        val result = expr()
        return if (idx == tokens.size) result else Double.NaN
    }
}

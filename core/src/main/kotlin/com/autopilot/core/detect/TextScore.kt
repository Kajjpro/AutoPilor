package com.autopilot.core.detect

import com.autopilot.core.model.TextMatch

object TextScore {
    private val spaces = Regex("\\s+")

    fun normalize(s: String): String = s.trim().replace(spaces, " ").lowercase()

    /** How well [candidate] matches [query], from 0 to 1. */
    fun score(candidate: String, query: String, mode: TextMatch): Float {
        val c = normalize(candidate)
        val q = normalize(query)
        if (q.isEmpty() || c.isEmpty()) return 0f
        if (c == q) return 1f
        return when (mode) {
            TextMatch.EXACT -> 0f
            TextMatch.CONTAINS -> contains(c, q)
            TextMatch.FUZZY -> maxOf(contains(c, q), similarity(c, q))
        }
    }

    /** Whole-word hits score above hits inside a word, so "On" prefers "Turn On" over "Continue". */
    private fun contains(c: String, q: String): Float {
        var i = c.indexOf(q)
        if (i < 0) return 0f
        val coverage = q.length.toFloat() / c.length
        while (i >= 0) {
            val startOk = i == 0 || !c[i - 1].isLetterOrDigit()
            val endOk = i + q.length == c.length || !c[i + q.length].isLetterOrDigit()
            if (startOk && endOk) return 0.90f + 0.09f * coverage
            i = c.indexOf(q, i + 1)
        }
        return 0.70f + 0.15f * coverage
    }

    fun similarity(a: String, b: String): Float {
        val longest = maxOf(a.length, b.length)
        return if (longest == 0) 1f else 1f - levenshtein(a, b).toFloat() / longest
    }

    private fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val sub = prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(sub, prev[j] + 1, cur[j - 1] + 1)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }
}

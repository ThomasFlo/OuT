package com.homestock.util

/** Lowercases and strips French accents for case/diacritic-insensitive matching. */
fun normalizeForSearch(s: String): String = s.lowercase()
    .replace("[éèêë]".toRegex(), "e")
    .replace("[àâä]".toRegex(), "a")
    .replace("[ùûü]".toRegex(), "u")
    .replace("[ôö]".toRegex(), "o")
    .replace("[îï]".toRegex(), "i")
    .replace("ç", "c")

/** True if every whitespace-separated term in [query] appears in [haystack]. */
fun matchesAllTerms(haystack: String, query: String): Boolean {
    val hay = normalizeForSearch(haystack)
    val terms = normalizeForSearch(query).split(" ").filter { it.isNotBlank() }
    return terms.isNotEmpty() && terms.all { hay.contains(it) }
}

/** 1728 → "1 728": French thousands grouping with a narrow no-break space (U+202F). */
fun formatThousands(n: Int): String {
    val digits = kotlin.math.abs(n.toLong()).toString()
    val sb = StringBuilder()
    for ((i, c) in digits.withIndex()) {
        if (i > 0 && (digits.length - i) % 3 == 0) sb.append('\u202F')
        sb.append(c)
    }
    return if (n < 0) "-$sb" else sb.toString()
}

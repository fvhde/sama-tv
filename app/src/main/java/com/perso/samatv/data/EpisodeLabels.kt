package com.perso.samatv.data

private val BLOCK_COMMENT = Regex("""/\*[\s\S]*?\*/""")
private val LINE_COMMENT = Regex("""(?m)^\s*//.*$""")

/** Drops JS comments so commented-out calls and code samples are not mistaken for live ones. */
internal fun stripJsComments(js: String): String = js.replace(BLOCK_COMMENT, "").replace(LINE_COMMENT, "")

/**
 * Rebuilds the episode names the site shows in its picker. Season pages call helpers from
 * videos.js inline, in order:
 *  - resetListe()            clears the list
 *  - creerListe(a, b)        appends "Episode a" .. "Episode b"
 *  - newSP(x)                appends "Episode x" (a special, counted as an offset)
 *  - newSPF("name")          appends "name" (a special, counted as an offset)
 *  - finirListe(d)           appends "Episode d" .. "Episode (count - specials)"
 * Index i of the result is option i of the site's picker, i.e. entry i of eps1..epsN.
 */
object EpisodeLabels {
    private val CALL = Regex("""\b(resetListe|creerListe|newSPF|newSP|finirListe\w*)\(([^()]*)\)""")
    private val STRING = Regex("""^\s*(?:"([^"]*)"|'([^']*)')\s*$""")

    /** [prefix] "Chapitre " for scan chapters, which use the same helpers (scans.js). */
    fun build(code: String, count: Int, prefix: String = "Episode "): List<String> {
        val labels = mutableListOf<String>()
        var specials = 0
        for (call in CALL.findAll(code)) {
            val args = call.groupValues[2].trim()
            when (call.groupValues[1]) {
                "resetListe" -> if (args.isEmpty()) {
                    labels.clear()
                    specials = 0
                }
                "creerListe" -> {
                    val bounds = args.split(',').mapNotNull { it.trim().toIntOrNull() }
                    if (bounds.size == 2) (bounds[0]..bounds[1]).mapTo(labels) { "$prefix$it" }
                }
                "newSP" -> literal(args)?.let {
                    labels += "$prefix$it"
                    specials++
                }
                "newSPF" -> stringLiteral(args)?.let {
                    labels += it
                    specials++
                }
                else -> args.toIntOrNull()?.let { start -> (start..(count - specials)).mapTo(labels) { "$prefix$it" } }
            }
        }
        // The site never shows more options than eps1 has entries, but it may show fewer.
        return if (labels.isNotEmpty()) labels.take(count) else List(count) { "$prefix${it + 1}" }
    }

    private fun stringLiteral(s: String): String? =
        STRING.find(s)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }

    private fun literal(s: String): String? =
        stringLiteral(s) ?: s.toDoubleOrNull()?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }
}

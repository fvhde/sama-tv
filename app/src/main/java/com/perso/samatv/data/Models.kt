package com.perso.samatv.data

data class AnimeCard(
    val slug: String,
    val title: String,
    val imageUrl: String,
    /** e.g. "Saison 2 · Épisode 9" on "latest episodes" cards. */
    val subtitle: String? = null,
    /** e.g. "saison2/vostfr" when the card points at a specific season. */
    val seasonPath: String? = null,
    /** Badges shown on the card: "VOSTFR", "VF", and "SCANS" for a work that only has scans. */
    val langs: List<String> = emptyList(),
)

data class HeroSlide(
    val slug: String,
    val title: String,
    val synopsis: String,
    val genres: List<String>,
    val imageUrl: String,
    val seasonPath: String?,
)

data class HomeSection(val title: String, val items: List<AnimeCard>)

data class HomeData(val hero: List<HeroSlide>, val sections: List<HomeSection>)

data class CataloguePage(val items: List<AnimeCard>, val hasNext: Boolean)

/** A season panel of an anime page; [path] looks like "saison1/vostfr" or "film/vostfr". */
data class Season(val name: String, val path: String) {
    val base: String get() = if ('/' in path) path.substringBeforeLast('/') else path
    val lang: String get() = if ('/' in path) path.substringAfterLast('/') else LANG_VOSTFR
}

const val LANG_VOSTFR = "vostfr"
const val LANG_VF = "vf"

data class AnimeDetails(
    val slug: String,
    val title: String,
    val altTitles: String,
    val meta: String,
    val synopsis: String,
    val genres: List<String>,
    val backdropUrl: String,
    val thumbUrl: String,
    val seasons: List<Season>,
    /** Scan panels ("Scans (couleur)" -> "scan/vf"): chapters to read. */
    val scans: List<Season> = emptyList(),
)

/**
 * A work's scan chapters, from its scan page: chapter i (0-based, [labels] order) has its pages at
 * /s2/scans/<workName>/<i + 1>/<page>.jpg, page = 1..[pageCount].
 */
data class ScanChapters(
    val workName: String,
    val labels: List<String>,
    /** Pages per chapter folder number (1-based); a missing folder isn't online yet. */
    val pages: Map<Int, Int>,
) {
    fun pageCount(index: Int): Int = pages[index + 1] ?: 0
}

data class SeasonEpisodes(
    val seasonUrl: String,
    /** One label per episode, in the order of the site's episode picker. */
    val labels: List<String>,
    /** Player (video host) names, in the order of the site's player picker. */
    val players: List<String>,
)

/** "saison2/vostfr" -> "Saison 2", "film/vf" -> "Films (VF)". */
fun seasonLabel(path: String): String {
    val base = path.substringBefore('/')
    val name = Regex("""saison(\d+)""").matchEntire(base)?.let { "Saison ${it.groupValues[1]}" }
        ?: when {
            base.startsWith("film") -> "Films"
            base.startsWith("oav") -> "OAV"
            else -> base.replaceFirstChar { it.titlecase() }
        }
    return if (path.substringAfter('/', "") == LANG_VF) "$name (VF)" else name
}

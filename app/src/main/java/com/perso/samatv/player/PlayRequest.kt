package com.perso.samatv.player

import android.content.Context
import android.content.Intent
import com.perso.samatv.data.WatchEntry

data class PlayRequest(
    val slug: String,
    val title: String,
    val imageUrl: String,
    val seasonName: String,
    val seasonPath: String,
    val episodeIndex: Int,
    val startSec: Double = 0.0,
) {
    fun intent(context: Context): Intent = Intent(context, PlayerActivity::class.java)
        .putExtra(EXTRA_SLUG, slug)
        .putExtra(EXTRA_TITLE, title)
        .putExtra(EXTRA_IMAGE, imageUrl)
        .putExtra(EXTRA_SEASON_NAME, seasonName)
        .putExtra(EXTRA_SEASON_PATH, seasonPath)
        .putExtra(EXTRA_EPISODE, episodeIndex)
        .putExtra(EXTRA_START, startSec)

    companion object {
        private const val EXTRA_SLUG = "slug"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_IMAGE = "image"
        private const val EXTRA_SEASON_NAME = "season_name"
        private const val EXTRA_SEASON_PATH = "season_path"
        private const val EXTRA_EPISODE = "episode"
        private const val EXTRA_START = "start"

        fun from(intent: Intent): PlayRequest? {
            val slug = intent.getStringExtra(EXTRA_SLUG) ?: return null
            val seasonPath = intent.getStringExtra(EXTRA_SEASON_PATH) ?: return null
            return PlayRequest(
                slug = slug,
                title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
                imageUrl = intent.getStringExtra(EXTRA_IMAGE).orEmpty(),
                seasonName = intent.getStringExtra(EXTRA_SEASON_NAME).orEmpty(),
                seasonPath = seasonPath,
                episodeIndex = intent.getIntExtra(EXTRA_EPISODE, 0),
                startSec = intent.getDoubleExtra(EXTRA_START, 0.0),
            )
        }
    }
}

/** Resume where we stopped, or start the next episode if this one was finished. */
fun WatchEntry.toPlayRequest() = PlayRequest(
    slug = slug,
    title = title,
    imageUrl = imageUrl,
    seasonName = seasonName,
    seasonPath = seasonPath,
    episodeIndex = if (finished) episodeIndex + 1 else episodeIndex,
    startSec = if (finished) 0.0 else positionSec,
)

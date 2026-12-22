package com.perso.samatv.download

import kotlinx.serialization.Serializable

/** What a download is, kept with it (in Media3's download request) so it can be listed and played offline. */
@Serializable
data class DownloadInfo(
    val slug: String,
    val title: String,
    val imageUrl: String,
    val seasonName: String,
    val seasonPath: String,
    val episodeIndex: Int,
    val episodeLabel: String,
    /** The season's episode labels: the player needs them without the network. */
    val labels: List<String> = emptyList(),
    val players: List<String> = emptyList(),
    /** Headers the video host wants (Referer…), filled in once the video is found. */
    val headers: Map<String, String> = emptyMap(),
    val addedAt: Long = System.currentTimeMillis(),
    /** Video height actually kept (480, 720, 1080…); null when unknown (an MP4 file). */
    val height: Int? = null,
) {
    val id: String get() = downloadId(slug, seasonPath, episodeIndex)
}

fun downloadId(slug: String, seasonPath: String, episodeIndex: Int) = "$slug~${seasonPath.replace('/', '~')}~$episodeIndex"

/** Asked for, but its video isn't found yet (see DownloadPreparer). */
@Serializable
data class PendingDownload(val info: DownloadInfo, val error: String? = null)

/** A video stream and the headers to fetch it with. */
data class MediaStream(val url: String, val headers: Map<String, String>) {
    val isHls: Boolean get() = url.contains(".m3u8", ignoreCase = true)
}

enum class DownloadState { WAITING, PREPARING, QUEUED, DOWNLOADING, DONE, FAILED }

data class DownloadItem(
    val info: DownloadInfo,
    val state: DownloadState,
    val percent: Float = 0f,
    val bytes: Long = 0,
    val error: String? = null,
) {
    val id: String get() = info.id
}

/** "350 Mo", "1,2 Go". */
fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> String.format(java.util.Locale.FRANCE, "%.1f Go", bytes / 1e9)
    bytes >= 1_000_000 -> "${bytes / 1_000_000} Mo"
    else -> "${bytes / 1_000} ko"
}

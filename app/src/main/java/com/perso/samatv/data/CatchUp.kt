package com.perso.samatv.data

/**
 * "Marquer comme vu (lu) jusqu'ici": when each episode of a season, from the first to the one held,
 * was seen. Null: already finished, left alone.
 *
 * "Reprendre" follows the most recent one, so the last of the list gets the latest time, and
 * filling gaps before an episode already finished doesn't move "Reprendre" back to them.
 * Never older than what the entry had: the sync keeps the most recent.
 */
fun catchUpTimes(finished: List<Boolean>, updatedAt: List<Long>, now: Long): List<Long?> {
    val end = if (finished.lastOrNull() == true) updatedAt.last() else now
    return finished.indices.map { i ->
        if (finished[i]) null else maxOf(end - (finished.lastIndex - i), updatedAt[i] + 1)
    }
}

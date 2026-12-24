package com.perso.samatv.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How scans are read. */
enum class ReadingMode(val label: String) {
    /** Pages one under the other: webtoons. */
    VERTICAL("Défilement vertical"),
    /** One page at a time, the next one on the left: manga. */
    RIGHT_TO_LEFT("Page par page · droite à gauche (manga)"),
    LEFT_TO_RIGHT("Page par page · gauche à droite"),
}

/** How the app shows on this device (phones and tablets; not synced). */
class DisplaySettings(context: Context) {
    private val prefs = context.getSharedPreferences("display", Context.MODE_PRIVATE)

    private val _statusBar = MutableStateFlow(prefs.getBoolean(KEY_STATUS_BAR, false))
    /** Keep the system's status bar (time, battery) above the screens, instead of filling the whole display. */
    val statusBar: StateFlow<Boolean> = _statusBar.asStateFlow()

    fun setStatusBar(shown: Boolean) {
        _statusBar.value = shown
        prefs.edit().putBoolean(KEY_STATUS_BAR, shown).apply()
    }

    /** How a show's scans were last read; for a show never opened, the mode chosen last. */
    fun readingMode(slug: String, scanPath: String): ReadingMode {
        val name = prefs.getString("$KEY_READING_MODE:$slug/$scanPath", null) ?: prefs.getString(KEY_READING_MODE, null)
        return ReadingMode.entries.find { it.name == name } ?: ReadingMode.VERTICAL
    }

    fun setReadingMode(slug: String, scanPath: String, mode: ReadingMode) {
        prefs.edit().putString("$KEY_READING_MODE:$slug/$scanPath", mode.name).putString(KEY_READING_MODE, mode.name).apply()
    }

    private companion object {
        const val KEY_READING_MODE = "reading_mode"
        const val KEY_STATUS_BAR = "status_bar"
    }
}

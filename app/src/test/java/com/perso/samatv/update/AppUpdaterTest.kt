package com.perso.samatv.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun comparesVersionsAsNumbers() {
        assertTrue(AppUpdater.isNewer("0.2.0", "0.1.0"))
        assertTrue(AppUpdater.isNewer("v0.10.0", "0.9.3"))
        assertTrue(AppUpdater.isNewer("1.0", "0.9.9"))
        assertFalse(AppUpdater.isNewer("0.2.0", "0.2.0"))
        assertFalse(AppUpdater.isNewer("0.1.9", "0.2.0"))
    }
}

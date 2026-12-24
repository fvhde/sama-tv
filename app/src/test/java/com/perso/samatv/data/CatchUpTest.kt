package com.perso.samatv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class CatchUpTest {
    @Test
    fun `the held episode ends up the most recent`() {
        assertEquals(listOf(998L, 999L, 1000L), catchUpTimes(listOf(false, false, false), listOf(0L, 0L, 0L), now = 1000L))
    }

    @Test
    fun `finished episodes are left alone`() {
        assertEquals(listOf(null, 999L, 1000L), catchUpTimes(listOf(true, false, false), listOf(5L, 0L, 0L), now = 1000L))
    }

    @Test
    fun `gaps before a finished episode stay older than it`() {
        assertEquals(listOf(498L, 499L, null), catchUpTimes(listOf(false, false, true), listOf(0L, 0L, 500L), now = 1000L))
    }

    @Test
    fun `never older than what was known`() {
        assertEquals(listOf(701L, null), catchUpTimes(listOf(false, true), listOf(700L, 500L), now = 1000L))
    }
}

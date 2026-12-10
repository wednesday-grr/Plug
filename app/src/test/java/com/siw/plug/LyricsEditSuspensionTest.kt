package com.siw.plug

import androidx.media3.common.Player
import com.siw.plug.logic.EditorPlaybackTarget
import com.siw.plug.logic.LyricsEditSuspension
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsEditSuspensionTest {
    private class FakeTarget : EditorPlaybackTarget {
        override var repeatMode = Player.REPEAT_MODE_ALL
        override var automixSuspended = false
        override var playbackSpeed = 1.07f
    }

    @Test
    fun enteringSuspendsAutomixAndHoldsTrackThenExitRestores() {
        val target = FakeTarget()
        val guard = LyricsEditSuspension(target)

        guard.enter()
        assertTrue(guard.isActive)
        assertTrue(target.automixSuspended)
        assertEquals(Player.REPEAT_MODE_ONE, target.repeatMode)
        assertEquals(1f, target.playbackSpeed, 0f)

        guard.exit()
        assertFalse(guard.isActive)
        assertFalse(target.automixSuspended)
        assertEquals(Player.REPEAT_MODE_ALL, target.repeatMode)
    }

    @Test
    fun repeatedEnterDoesNotOverwriteSavedRepeatMode() {
        val target = FakeTarget().apply { repeatMode = Player.REPEAT_MODE_OFF }
        val guard = LyricsEditSuspension(target)
        guard.enter()
        guard.enter()
        guard.exit()
        guard.exit()
        assertEquals(Player.REPEAT_MODE_OFF, target.repeatMode)
        assertFalse(target.automixSuspended)
    }
}

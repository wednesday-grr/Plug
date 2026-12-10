package com.siw.plug.logic

import androidx.media3.common.Player

/** Surface of the playback engine that the lyrics editor suspends while it is open. */
interface EditorPlaybackTarget {
    var repeatMode: Int
    var automixSuspended: Boolean
    var playbackSpeed: Float
}

/**
 * While the lyrics editor is open, AutoMix is suspended and the current track is held on repeat so
 * it never auto-advances or crossfades; the previous state is restored on exit.
 */
class LyricsEditSuspension(private val target: EditorPlaybackTarget) {
    private var savedRepeatMode = Player.REPEAT_MODE_OFF
    var isActive = false
        private set

    fun enter() {
        if (isActive) return
        isActive = true
        savedRepeatMode = target.repeatMode
        target.automixSuspended = true
        target.repeatMode = Player.REPEAT_MODE_ONE
        target.playbackSpeed = 1f
    }

    fun exit() {
        if (!isActive) return
        isActive = false
        target.repeatMode = savedRepeatMode
        target.automixSuspended = false
    }
}

package com.siw.plug

import android.app.Application
import androidx.media3.common.MediaItem
import com.siw.plug.ui.components.resolveBeatGridUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29])
class TransitionOverlayUriTest {
    @Test
    fun itemWithOnlyAMediaIdStillResolvesToItsMediaStoreFile() {
        // Queue items from the browser carry no localConfiguration; the overlay needs a decodable uri anyway.
        val uri = resolveBeatGridUri(MediaItem.Builder().setMediaId("42").build())
        assertNotNull(uri)
        assertEquals("content://media/external/audio/media/42", uri.toString())
    }
}

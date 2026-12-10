/*
 *     Copyright (C) 2023 Akane Foundation
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     Gramophone is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.siw.plug.ui.components

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.DialogInterface
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.os.SystemClock
import android.text.format.DateFormat
import android.util.AttributeSet
import android.view.AbsSavedState
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.widget.TooltipCompat
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.animation.addListener
import androidx.core.animation.doOnEnd
import androidx.core.content.edit
import androidx.core.graphics.Insets
import androidx.core.graphics.TypefaceCompat
import androidx.core.os.BundleCompat
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.postOnAnimationDelayed
import androidx.core.widget.NestedScrollView
import androidx.core.widget.TextViewCompat
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.ViewModel
import androidx.media3.common.C
import androidx.media3.common.HeartRating
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.Log
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.preference.PreferenceManager
import coil3.asDrawable
import coil3.dispose
import coil3.imageLoader
import coil3.request.Disposable
import coil3.request.ImageRequest
import coil3.request.allowConversionToBitmap
import coil3.request.allowHardware
import coil3.request.error
import coil3.size.Scale
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.siw.plug.R
import com.siw.plug.logic.PlugPlaybackService
import com.siw.plug.logic.getLyricsAndAttribution
import com.siw.plug.logic.clone
import com.siw.plug.logic.dpToPx
import com.siw.plug.logic.fadInAnimation
import com.siw.plug.logic.fadOutAnimation
import com.siw.plug.logic.getAudioFormat
import com.siw.plug.logic.getBooleanStrict
import com.siw.plug.logic.getIntStrict
import com.siw.plug.logic.getLyrics
import com.siw.plug.logic.getTimer
import com.siw.plug.logic.playOrPause
import com.siw.plug.logic.setTextAnimation
import com.siw.plug.logic.setTimer
import com.siw.plug.logic.startAnimation
import com.siw.plug.logic.updateMargin
import com.siw.plug.logic.utils.AudioFormatDetector
import com.siw.plug.logic.utils.AudioFormatDetector.AudioFormatInfo
import com.siw.plug.logic.utils.AudioFormatDetector.AudioQuality
import com.siw.plug.logic.utils.AudioFormatDetector.SpatialFormat
import com.siw.plug.logic.utils.CalculationUtils
import com.siw.plug.logic.utils.ColorUtils
import com.siw.plug.logic.utils.Flags
import com.siw.plug.logic.utils.SemanticLyrics
import com.siw.plug.logic.utils.SpicyLyricsAttribution
import com.siw.plug.ui.MainActivity
import com.siw.plug.ui.fragments.ArtistSubFragment
import com.siw.plug.ui.fragments.DetailDialogFragment
import com.siw.plug.ui.fragments.GeneralSubFragment
import uk.akane.libphonograph.items.albumId
import uk.akane.libphonograph.items.artistId
import uk.akane.libphonograph.manipulator.PlaylistSerializer.Entry
import java.text.NumberFormat
import java.text.ParseException
import kotlin.math.max
import kotlin.math.min
import kotlin.coroutines.coroutineContext

internal fun djTransitionEffectLabelResource(effect: String?): Int = when (effect) {
    "bass_swap" -> R.string.dj_bass_swap
    "filter_sweep" -> R.string.dj_filter_sweep
    "echo_out" -> R.string.dj_echo_out
    "vinyl_brake" -> R.string.dj_vinyl_brake
    "vocal_swap" -> R.string.dj_vocal_swap
    "eq_transition" -> R.string.automix_transition_eq
    "high_pass_intro" -> R.string.automix_transition_high_pass_intro
    "reverb_tail" -> R.string.automix_transition_reverb_tail
    "tremolo_fade" -> R.string.automix_transition_tremolo_fade
    "fade" -> R.string.automix_transition_fade
    "rise" -> R.string.automix_transition_rise
    "loop_transition" -> R.string.automix_transition_loop
    "exponential_fade" -> R.string.automix_transition_exponential_fade
    "s_curve_fade" -> R.string.automix_transition_s_curve_fade
    "loudness_matching" -> R.string.dj_loudness_matching
    "energy_matching" -> R.string.dj_energy_matching
    "stem_automix" -> R.string.dj_stem_automix
    "instrumental_drop" -> R.string.dj_instrumental_drop
    "instrumental_fade" -> R.string.dj_instrumental_fade
    "vocal_to_instrumental" -> R.string.dj_vocal_to_instrumental
    "instrumental_to_vocal" -> R.string.dj_instrumental_to_vocal
    "smooth" -> R.string.dj_crossfade
    else -> R.string.dj_crossfade
}

@SuppressLint("NotifyDataSetChanged")
class FullBottomSheet
    (context: Context, attrs: AttributeSet?, defStyleAttr: Int, defStyleRes: Int) :
    ConstraintLayout(context, attrs, defStyleAttr, defStyleRes), Player.Listener,
    SharedPreferences.OnSharedPreferenceChangeListener, MaterialButton.OnCheckedChangeListener {
    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) :
            this(context, attrs, defStyleAttr, 0)

    constructor(context: Context, attrs: AttributeSet?) : this(context, attrs, 0)

    private val activity
        get() = context as MainActivity
    private val instance: MediaBrowser?
        get() = activity.getPlayer()
    var minimize: (() -> Unit)? = null

    private val viewModel by activity.viewModels<MyViewModel>()
    private var wrappedContext: Context? = null
    private var currentJob: CoroutineScope? = null
    private var currentDisposable: Disposable? = null
    private var isUserTracking = false
    private var runnableRunning = false
    private var firstTime = false
    private var enableQualityInfo = false
    private val djDisplayState = DjInfoDisplayState()
    private var djScope: CoroutineScope? = null
    private var djTicker: Job? = null
    private var djRequest: Job? = null
    private var djGeneration = 0
    private var qualityInfo: AudioFormatInfo? = null
    private var displayedDj: Boolean? = null
    private var djTransitioning = false
    private var djText = ""
    private var currentDjText = ""
    private var nextDjText = ""
    private var nextDjAvailable = false
    private var djStatusText: String? = null

    private val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
    private var currentFormat: AudioFormatDetector.AudioFormats? = null

    companion object {
        const val SLIDER_UPDATE_INTERVAL: Long = 100
        const val BACKGROUND_COLOR_TRANSITION_SEC: Long = 300
        const val FOREGROUND_COLOR_TRANSITION_SEC: Long = 150
        const val LYRIC_FADE_TRANSITION_SEC: Long = 125
        private const val TAG = "FullBottomSheet"
    }

    private val touchListener =
        object : SeekBar.OnSeekBarChangeListener, Slider.OnSliderTouchListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dest = instance?.mediaMetadata?.durationMs
                    if (dest != null) {
                        bottomSheetFullPosition.text =
                            CalculationUtils.convertDurationToTimeStamp((progress.toLong()))
                    }
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserTracking = true
                progressDrawable.animate = false
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val mediaId = instance?.currentMediaItem
                if (mediaId != null) {
                    if (seekBar != null) {
                        instance?.seekTo((seekBar.progress.toLong()))
                        bottomSheetFullLyricView.updateLyricPositionFromPlaybackPos()
                    }
                }
                isUserTracking = false
                progressDrawable.animate =
                    instance?.isPlaying == true || instance?.playWhenReady == true
            }

            override fun onStartTrackingTouch(slider: Slider) {
                isUserTracking = true
            }

            override fun onStopTrackingTouch(slider: Slider) {
                val mediaId = instance?.currentMediaItem
                if (mediaId != null) {
                    instance?.seekTo((slider.value.toLong()))
                    bottomSheetFullLyricView.updateLyricPositionFromPlaybackPos()
                }
                isUserTracking = false
            }
        }
    private val formatUpdateRunnable = Runnable {
        updateQualityIndicators(
            if (enableQualityInfo)
                AudioFormatDetector.detectAudioFormat(currentFormat) else null
        )
    }
    var visibilityDueToLyrics: Int = VISIBLE
        set(value) {
            if (field != value) {
                field = value
                if (visibilityDueToBottomSheet == VISIBLE) {
                    visibility = value
                }
            }
        }
    var visibilityDueToBottomSheet: Int = GONE
        set(value) {
            if (field != value) {
                field = value
                if (value == VISIBLE) {
                    visibility = visibilityDueToLyrics
                } else {
                    visibility = value
                }
            }
        }
    private val bottomSheetFullCover: TransformableImageView
    private val bottomSheetFullTitle: TextView
    private val bottomSheetFullSubtitle: TextView
    private val bottomSheetFullControllerButton: MaterialButton
    private val bottomSheetFullNextButton: MaterialButton
    private val bottomSheetFullPreviousButton: MaterialButton
    private val bottomSheetFullDuration: TextView
    private val bottomSheetFullPosition: TextView
    private var bottomSheetFullQualityDetails: TextView
    private val bottomSheetFullSlideUpButton: MaterialButton
    private val bottomSheetShuffleButton: MaterialButton
    private val bottomSheetLoopButton: MaterialButton
    private val bottomSheetPlaylistButton: MaterialButton
    private val bottomSheetTimerButton: MaterialButton
    private val bottomSheetPlaybackSpeedButton: MaterialButton
    private val bottomSheetTransitionInfoButton: MaterialButton?
    private val bottomSheetFavoriteButton: MaterialButton
    val bottomSheetLyricButton: MaterialButton
    private val bottomSheetFullSeekBar: SeekBar
    private val bottomSheetFullSlider: Slider
    private val bottomSheetFullCoverFrame: MaterialCardView
    private var inlineLyricsBox: View? = null
    private var inlineLyricView: NewLyricsView? = null
    private var inlineLyricsAllowed = false
    private var lyricsOpenedFromBox = false    // Portrait-only backdrop views; null in layouts that do not define them (e.g. landscape).
    private val timestampsShareRowWithDetails: Boolean
    val bottomSheetFullLyricView: LyricsView by lazy { (parent as ViewGroup).findViewById(R.id.lyric_frame)!! }
    private val progressDrawable: SquigglyProgress
    private var pqs: PlaylistQueueSheet? = null
    private var transitionInfoSheet: AudioQualityInfoBottomSheet? = null

    init {
        inflate(context, R.layout.full_player, this)
        bottomSheetFullCoverFrame = findViewById(R.id.album_cover_frame)
        bottomSheetFullCover = findViewById(R.id.full_sheet_cover)
        bottomSheetFullTitle = findViewById(R.id.full_song_name)
        bottomSheetFullSubtitle = findViewById(R.id.full_song_artist)
        bottomSheetFullPreviousButton = findViewById(R.id.sheet_previous_song)
        bottomSheetFullControllerButton = findViewById(R.id.sheet_mid_button)
        bottomSheetFullNextButton = findViewById(R.id.sheet_next_song)
        bottomSheetFullPosition = findViewById(R.id.position)
        bottomSheetFullDuration = findViewById(R.id.duration)
        bottomSheetFullSeekBar = findViewById(R.id.slider_squiggly)
        bottomSheetFullSlider = findViewById(R.id.slider_vert)
        bottomSheetFullSlideUpButton = findViewById(R.id.slide_down)
        bottomSheetShuffleButton = findViewById(R.id.sheet_random)
        bottomSheetLoopButton = findViewById(R.id.sheet_loop)
        bottomSheetTimerButton = findViewById(R.id.timer)
        bottomSheetPlaybackSpeedButton = findViewById(R.id.playback_speed)
        bottomSheetFavoriteButton = findViewById(R.id.favor)
        bottomSheetPlaylistButton = findViewById(R.id.playlist)
        bottomSheetLyricButton = findViewById(R.id.lyrics)
        bottomSheetFullQualityDetails = findViewById(R.id.quality_details)
        bottomSheetTransitionInfoButton = findViewById(R.id.transition_info)
        setupInlineLyrics()
        timestampsShareRowWithDetails =
            bottomSheetFullQualityDetails.parent === bottomSheetFullPosition.parent
        bottomSheetTransitionInfoButton?.setOnClickListener {
            showTransitionInfo()
        }
        if (!Flags.FORMAT_INFO_DIALOG && !timestampsShareRowWithDetails) {
            bottomSheetFullQualityDetails.setOnClickListener { showTransitionInfo() }
        }
        refreshSettings(null)
        prefs.registerOnSharedPreferenceChangeListener(this)
        addView(
            androidx.compose.ui.platform.ComposeView(context).apply {
                // Above the cover card's elevation so the artwork never draws over the overlay.
                elevation = 48f * resources.displayMetrics.density
                setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
                setContent {
                    com.siw.plug.ui.PlugTheme(pureDark = false) {
                        TransitionOverlay(context.applicationContext)
                    }
                }
            },
            overlayLayoutParams(),
        )
        activity.controllerViewModel.customCommandListeners.addCallback(activity.lifecycle) { _, command, args ->
            when (command.customAction) {
                PlugPlaybackService.SERVICE_TIMER_CHANGED -> updateTimer()

                PlugPlaybackService.SERVICE_GET_LYRICS -> {
                    val (parsedLyrics, attribution) =
                        instance?.getLyricsAndAttribution() ?: (null to null)
                    bottomSheetFullLyricView.updateLyrics(parsedLyrics, attribution)
                    updateInlineLyrics(parsedLyrics, attribution)
                }

                PlugPlaybackService.CLIENT_AUTOMIX_LYRICS -> {
                    bottomSheetFullLyricView.updateAutomixLyrics(args)
                }

                PlugPlaybackService.SERVICE_GET_AUDIO_FORMAT -> {
                    val format = instance?.getAudioFormat()
                    this.currentFormat = format
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                        !handler.hasCallbacks(formatUpdateRunnable)
                    ) {
                        // TODO: is 300ms long enough wait for stuff like bitrate? 100ms isn't.
                        handler.postDelayed(formatUpdateRunnable, 300)
                    }
                }

                else -> {
                    return@addCallback Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
                }
            }
            return@addCallback Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        val seekBarProgressWavelength =
            context.resources
                .getDimensionPixelSize(R.dimen.media_seekbar_progress_wavelength)
                .toFloat()
        val seekBarProgressAmplitude =
            context.resources
                .getDimensionPixelSize(R.dimen.media_seekbar_progress_amplitude)
                .toFloat()
        val seekBarProgressPhase =
            context.resources
                .getDimensionPixelSize(R.dimen.media_seekbar_progress_phase)
                .toFloat()
        val seekBarProgressStrokeWidth =
            context.resources
                .getDimensionPixelSize(R.dimen.media_seekbar_progress_stroke_width)
                .toFloat()

        bottomSheetFullSeekBar.progressDrawable = SquigglyProgress().also {
            progressDrawable = it
            it.waveLength = seekBarProgressWavelength
            it.lineAmplitude = seekBarProgressAmplitude
            it.phaseSpeed = seekBarProgressPhase
            it.strokeWidth = seekBarProgressStrokeWidth
            it.transitionEnabled = true
            it.animate = false
        }

        bottomSheetFullCover.setOnClickListener {
            activity.startFragment(DetailDialogFragment()) {
                putString("Id", instance?.currentMediaItem?.mediaId)
            }
        }

        bottomSheetFullTitle.setOnClickListener {
            minimize?.invoke()
            activity.startFragment(GeneralSubFragment()) {
                putString("Id", instance?.currentMediaItem?.mediaMetadata?.albumId?.toString())
                putInt("Item", R.id.album)
            }
        }

        if (Flags.FORMAT_INFO_DIALOG) {
            bottomSheetFullQualityDetails.setOnClickListener {
                MaterialAlertDialogBuilder(wrappedContext ?: context)
                    .setTitle(R.string.audio_signal_chain)
                    .setMessage(
                        currentFormat?.prettyToString(context)
                            ?: context.getString(R.string.audio_not_initialized)
                    )
                    .setPositiveButton(android.R.string.ok) { _, _ -> }
                    .show()
            }
        }

        bottomSheetFullSubtitle.setOnClickListener {
            minimize?.invoke()
            activity.startFragment(ArtistSubFragment()) {
                putString("Id", instance?.currentMediaItem?.mediaMetadata?.artistId?.toString())
                putInt("Item", R.id.artist)
            }
        }

        bottomSheetTimerButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            val t = instance?.getTimer()
            val currentText = if (t?.first != null) context.getString(R.string.timer_expiry,
                DateFormat.getTimeFormat(context).format(System.currentTimeMillis() + t.first!!)
            ) else if (t?.second == true) context.getString(R.string.timer_expiry_end_of_this_song)
            else null
            if (currentText != null) {
                val dialog = MaterialAlertDialogBuilder(wrappedContext ?: context)
                    .setTitle(R.string.timer)
                    .setView(R.layout.dialog_sleep_timer_active)
                    .setNeutralButton(R.string.unset)  { _, _ ->
                        instance?.setTimer(0, false)
                    }
                    .setPositiveButton(android.R.string.ok) { _, _ -> }
                    .show()
                dialog.findViewById<TextView>(R.id.textView)!!.text = currentText
                dialog.findViewById<CheckBox>(R.id.checkBox)!!.let {
                    if (t!!.first == null) {
                        it.visibility = GONE
                    } else {
                        it.isChecked = t.second
                        it.setOnCheckedChangeListener { _, value ->
                            val newTime = instance?.getTimer()
                            instance?.setTimer(newTime?.first ?: 0, value)
                        }
                    }
                }
            } else {
                val dialog = MaterialAlertDialogBuilder(wrappedContext ?: context)
                    .setTitle(R.string.timer)
                    .setView(R.layout.dialog_sleep_timer)
                    .setNegativeButton(android.R.string.cancel) { _, _ -> }
                    .show()
                val lv = dialog.findViewById<ListView>(R.id.listView)!!
                val checkbox = dialog.findViewById<CheckBox>(R.id.checkBox)!!
                checkbox.isChecked = prefs.getBooleanStrict("lastTimerEos", false)
                val minutes = listOf(0, 1, 3, 5, 10, 15, 20, 30, 45, 60, 90)
                val items = minutes.map {
                    if (it > 0)
                        context.resources.getQuantityString(
                            R.plurals.minutes, it,
                            it
                        )
                    else
                        context.resources.getString(R.string.timer_end_of_this_song)
                } + context.resources.getString(R.string.other)
                lv.adapter = ArrayAdapter(
                    context, android.R.layout.simple_list_item_1,
                    items
                )
                lv.onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
                    dialog.dismiss()
                    if (position == minutes.size) {
                        lateinit var et: EditText
                        lateinit var cb: CheckBox
                        // TODO find out why wrapped context does not work
                        val dialog2 = MaterialAlertDialogBuilder(context)
                            .setTitle(R.string.timer)
                            .setView(R.layout.dialog_sleep_timer_custom)
                            .setPositiveButton(android.R.string.ok) { _, _ ->
                                try {
                                    instance?.setTimer((NumberFormat.getInstance().parse(
                                        et.editableText.toString())!!.toFloat() * 60f *
                                            1000f).toInt(), cb.isChecked)
                                } catch (_: ParseException) {
                                    // race condition with button enable
                                }
                            }
                            .setNegativeButton(android.R.string.cancel) { _, _ -> }
                            .show()
                        val b = dialog2.getButton(DialogInterface.BUTTON_POSITIVE)
                        b.isEnabled = false
                        et = dialog2.findViewById(R.id.editText)!!
                        et.addTextChangedListener {
                            b.isEnabled = try {
                                NumberFormat.getInstance().parse(it.toString())!!.toFloat()
                                true
                            } catch (_: ParseException) {
                                false
                            }
                        }
                        cb = dialog2.findViewById(R.id.checkBox)!!
                        cb.isChecked = checkbox.isChecked
                    } else {
                        val duration = minutes[position] * 60 * 1000
                        val eos = duration == 0 || checkbox.isChecked
                        instance?.setTimer(duration, eos)
                    }
                }
            }
        }

        bottomSheetLoopButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            instance?.repeatMode = when (instance?.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_OFF
                else -> throw IllegalStateException()
            }
        }

        bottomSheetPlaybackSpeedButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            if (instance != null)
                showPlaybackSpeedDialog()
        }

        bottomSheetFavoriteButton.addOnCheckedChangeListener(this)

        bottomSheetPlaylistButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            if (instance != null)
                pqs = PlaylistQueueSheet(wrappedContext ?: context, activity).also { it.show() }
        }
        bottomSheetFullControllerButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            instance?.playOrPause()
        }
        bottomSheetFullPreviousButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            instance?.seekToPrevious()
        }
        bottomSheetFullPreviousButton.setOnLongClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.LONG_PRESS)
            instance?.seekBack()
            true
        }
        bottomSheetFullNextButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            instance?.seekToNext()
        }
        bottomSheetFullNextButton.setOnLongClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.LONG_PRESS)
            instance?.seekForward()
            true
        }
        bottomSheetShuffleButton.addOnCheckedChangeListener { _, isChecked ->
            instance?.shuffleModeEnabled = isChecked
        }

        bottomSheetFullSlider.addOnChangeListener { _, value, isUser ->
            if (isUser) {
                val dest = instance?.mediaMetadata?.durationMs
                if (dest != null) {
                    bottomSheetFullPosition.text =
                        CalculationUtils.convertDurationToTimeStamp((value).toLong())
                }
            }
        }

        bottomSheetFullSeekBar.setOnSeekBarChangeListener(touchListener)
        bottomSheetFullSlider.addOnSliderTouchListener(touchListener)

        bottomSheetFullSlideUpButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            minimize?.invoke()
        }

        bottomSheetLyricButton.setOnClickListener {
            lyricsOpenedFromBox = false
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            bottomSheetFullLyricView.fadInAnimation(LYRIC_FADE_TRANSITION_SEC)
        }

        bottomSheetShuffleButton.setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
        }

        val colorSecondaryContainer =
            MaterialColors.getColor(
                context,
                com.google.android.material.R.attr.colorSecondaryContainer,
                -1
            )
        val colorSurface = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorSurface,
            -1
        )
        val backgroundProcessedColor = ColorUtils.getColor(
            colorSurface,
            ColorUtils.ColorType.COLOR_BACKGROUND_ELEVATED,
            context
        )
        val colorContrastFainted = ColorUtils.getColor(
            colorSecondaryContainer,
            ColorUtils.ColorType.COLOR_CONTRAST_FAINTED,
            context
        )
        setBackgroundColor(backgroundProcessedColor)
        bottomSheetFullSlider.trackInactiveTintList = ColorStateList.valueOf(colorContrastFainted)

        activity.controllerViewModel.addRecreationalPlayerListener(activity.lifecycle, this) {
            firstTime = true
            updateTimer()
            onRepeatModeChanged(instance?.repeatMode ?: Player.REPEAT_MODE_OFF)
            onShuffleModeEnabledChanged(instance?.shuffleModeEnabled == true)
            onPlaybackStateChanged(instance?.playbackState ?: Player.STATE_IDLE)
            onMediaItemTransition(
                instance?.currentMediaItem,
                Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
            )
            onMediaMetadataChanged(instance?.mediaMetadata ?: MediaMetadata.EMPTY)
            firstTime = false
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val colorPrimary =
            MaterialColors.getColor(
                context,
                androidx.appcompat.R.attr.colorPrimary,
                -1
            )
        val colorSurface = MaterialColors.getColor(
            context,
            com.google.android.material.R.attr.colorSurface,
            -1
        )
        val backgroundProcessedColor = ColorUtils.getColor(
            colorSurface,
            ColorUtils.ColorType.COLOR_BACKGROUND_ELEVATED,
            context
        )
        bottomSheetFullLyricView.updateTextColor(
            androidx.core.graphics.ColorUtils.compositeColors(
                androidx.core.graphics.ColorUtils.setAlphaComponent(colorPrimary, 77),
                backgroundProcessedColor
            ),
            colorPrimary,
            androidx.core.graphics.ColorUtils.compositeColors(
                androidx.core.graphics.ColorUtils.setAlphaComponent(colorPrimary, 200),
                backgroundProcessedColor
            ),
        )
        bottomSheetFullSeekBar.progressTintList = ColorStateList.valueOf(colorPrimary)
    }

    override fun onSaveInstanceState(): Parcelable {
        return Bundle().apply {
            putParcelable("Super", super.onSaveInstanceState())
            putBoolean("Lyrics", bottomSheetFullLyricView.isVisible)
        }
    }

    override fun onRestoreInstanceState(state: Parcelable?) {
        state as Bundle?
        if (state != null) {
            bottomSheetFullLyricView.isVisible = state.getBoolean("Lyrics")
            super.onRestoreInstanceState(BundleCompat.getParcelable(state, "Super", AbsSavedState::class.java))
        } else {
            super.onRestoreInstanceState(null)
        }
    }

    private fun updateTimer() {
        val t = instance?.getTimer()
        bottomSheetTimerButton.isChecked = t?.first != null || t?.second == true
        TooltipCompat.setTooltipText(
            bottomSheetTimerButton,
            if (t?.first != null) context.getString(
                if (t.second) R.string.timer_expiry_eos else R.string.timer_expiry,
                DateFormat.getTimeFormat(context).format(System.currentTimeMillis() + t.first!!)
            ) else if (t?.second == true) context.getString(R.string.timer_expiry_end_of_this_song)
            else context.getString(R.string.timer)
        )
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (key == "color_accuracy" || key == "content_based_color") {
            if (DynamicColors.isDynamicColorAvailable() &&
                prefs.getBooleanStrict("content_based_color", true)
            ) {
                addColorScheme()
            } else {
                removeColorScheme()
            }
        } else {
            refreshSettings(key)
        }
    }

    private fun refreshSettings(key: String?) {
        if (key == null || key == "default_progress_bar") {
            if (prefs.getBooleanStrict("default_progress_bar", false)) {
                bottomSheetFullSlider.visibility = VISIBLE
                bottomSheetFullSeekBar.visibility = GONE
            } else {
                bottomSheetFullSlider.visibility = GONE
                bottomSheetFullSeekBar.visibility = VISIBLE
            }
        }
        if (key == null || key == "audio_quality_info") {
            enableQualityInfo = prefs.getBooleanStrict("audio_quality_info", false)
            updateQualityIndicators(
                if (enableQualityInfo)
                    AudioFormatDetector.detectAudioFormat(currentFormat) else null
            )
        }
        if (key == null || key == "centered_title") {
            if (prefs.getBooleanStrict("centered_title", false)) {
                bottomSheetFullTitle.gravity = Gravity.CENTER
                bottomSheetFullSubtitle.gravity = Gravity.CENTER
            } else {
                bottomSheetFullTitle.gravity = Gravity.CENTER_HORIZONTAL or Gravity.START
                bottomSheetFullSubtitle.gravity = Gravity.CENTER_HORIZONTAL or Gravity.START
            }
        }
        if (key == null || key == "bold_title") {
            if (prefs.getBooleanStrict("bold_title", true)) {
                bottomSheetFullTitle.typeface = TypefaceCompat.create(context, null, 600, false)
            } else {
                bottomSheetFullTitle.typeface = TypefaceCompat.create(context, null, 400, false)
            }
        }
        if (key == null || key == "album_round_corner") {
            bottomSheetFullCoverFrame.radius = prefs.getIntStrict(
                "album_round_corner",
                context.resources.getInteger(R.integer.round_corner_radius)
            ).dpToPx(context).toFloat()
        }
        if (key == null || key == "cookie_cover") {
            bottomSheetFullCover.setClip(prefs.getBooleanStrict("cookie_cover", false))
        }
    }

    private fun showPlaybackSpeedDialog() {
        val context = wrappedContext ?: context
        val initialPlaybackParameters = instance!!.playbackParameters
        val wantsToBeLocked = prefs.getBoolean("playback_tempo_pitch_locked", true)
        val isLocked =
            initialPlaybackParameters.pitch == initialPlaybackParameters.speed && wantsToBeLocked

        val tempoSlider = Slider(context).apply {
            valueFrom = 0.25f
            valueTo = 4.0f
            stepSize = 0.01f
            value = initialPlaybackParameters.speed.coerceIn(0.25f, 4.0f)
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { layoutParams = it }
        }

        val tempoText = TextView(context).apply {
            text = context.getString(
                R.string.tempo_pitch_value,
                context.getString(R.string.tempo),
                tempoSlider.value
            )
            gravity = Gravity.CENTER
            textSize = 16f
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { layoutParams = it }
        }

        val pitchSlider = Slider(context).apply {
            valueFrom = 0.25f
            valueTo = 4.0f
            stepSize = 0.01f
            value = initialPlaybackParameters.pitch.coerceIn(0.25f, 4.0f)
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { layoutParams = it }
        }

        val pitchText = TextView(context).apply {
            text = context.getString(
                R.string.tempo_pitch_value,
                context.getString(R.string.pitch),
                pitchSlider.value
            )
            gravity = Gravity.CENTER
            textSize = 16f
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { layoutParams = it }
        }

        val lockCheckbox = MaterialCheckBox(context).apply {
            text = context.getString(R.string.lock_tempo_pitch)
            isChecked = isLocked
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).also { layoutParams = it }
        }

        pitchSlider.isEnabled = !isLocked
        pitchText.isEnabled = !isLocked

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                48.dpToPx(context), 16.dpToPx(context),
                48.dpToPx(context), 0
            )
            addView(tempoText)
            addView(tempoSlider)
            addView(pitchText)
            addView(pitchSlider)
            addView(lockCheckbox)
        }

        tempoSlider.addOnChangeListener { _, value, fromUser ->
            tempoText.text = context.getString(
                R.string.tempo_pitch_value,
                context.getString(R.string.tempo),
                value
            )
            if (fromUser) {
                if (lockCheckbox.isChecked) {
                    pitchSlider.value = value
                }
                instance?.playbackParameters =
                    PlaybackParameters(tempoSlider.value, pitchSlider.value)
            }
        }

        pitchSlider.addOnChangeListener { _, value, fromUser ->
            pitchText.text = context.getString(
                R.string.tempo_pitch_value,
                context.getString(R.string.pitch),
                value
            )
            if (fromUser) {
                instance?.playbackParameters =
                    PlaybackParameters(tempoSlider.value, pitchSlider.value)
            }
        }

        lockCheckbox.setOnCheckedChangeListener { _, isChecked ->
            pitchSlider.isEnabled = !isChecked
            pitchText.isEnabled = !isChecked
            if (isChecked) {
                pitchSlider.value = tempoSlider.value
                instance?.playbackParameters =
                    PlaybackParameters(tempoSlider.value, pitchSlider.value)
            }
        }

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.playback_speed)
            .setView(NestedScrollView(context).apply { addView(container) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                prefs.edit {
                    putBoolean("playback_tempo_pitch_locked", lockCheckbox.isChecked)
                }
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                instance?.playbackParameters = initialPlaybackParameters
                if (wantsToBeLocked != isLocked) { // if external app changed speed/pitch.
                    prefs.edit {
                        putBoolean("playback_tempo_pitch_locked", false)
                    }
                }
            }
            .setNeutralButton(R.string.reset) { _, _ ->
                prefs.edit {
                    putBoolean("playback_tempo_pitch_locked", true)
                }
                instance?.playbackParameters = PlaybackParameters(1f, 1f)
            }
            .show()
    }

    fun onStart() {
        if (djScope == null) djScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        updateDjDisplay()
        updateDjTicker()
    }

    fun onStop() {
        pqs?.dismiss()
        transitionInfoSheet?.dismiss()
        transitionInfoSheet = null
        runnableRunning = false
        djScope?.cancel()
        djScope = null
        djTicker = null
        djRequest = null
        djDisplayState.reset()
    }

    private fun showTransitionInfo() {
        transitionInfoSheet?.dismiss()
        transitionInfoSheet = AudioQualityInfoBottomSheet(wrappedContext ?: context, { instance }).also { sheet ->
            sheet.show()
        }
    }

    private fun isLandscapeSplit() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
        resources.configuration.screenWidthDp >= 600

    /** Portrait covers the whole sheet; landscape is pinned to the artwork pane only. */
    private fun overlayLayoutParams(): LayoutParams =
        if (!isLandscapeSplit()) LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        else LayoutParams(0, 0).apply {
            val frameId = bottomSheetFullCoverFrame.id
            startToStart = frameId
            endToEnd = frameId
            topToTop = frameId
            bottomToBottom = frameId
        }

    override fun setBackgroundColor(color: Int) {
        super.setBackgroundColor(color)
    }

    override fun onDetachedFromWindow() {
        onStop()
        handler?.removeCallbacks(formatUpdateRunnable)
        super.onDetachedFromWindow()
    }

    override fun dispatchApplyWindowInsets(platformInsets: WindowInsets): WindowInsets {
        val insets = WindowInsetsCompat.toWindowInsetsCompat(platformInsets)
        val myInsets = insets.getInsets(
            WindowInsetsCompat.Type.systemBars()
                    or WindowInsetsCompat.Type.displayCutout()
        )
        setPadding(myInsets.left, myInsets.top, myInsets.right, myInsets.bottom)
        ViewCompat.dispatchApplyWindowInsets(bottomSheetFullLyricView, insets.clone())
        return WindowInsetsCompat.Builder(insets)
            .setInsets(
                WindowInsetsCompat.Type.systemBars()
                        or WindowInsetsCompat.Type.displayCutout(), Insets.NONE
            )
            .setInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars()
                        or WindowInsetsCompat.Type.displayCutout(), Insets.NONE
            )
            .build()
            .toWindowInsets()!!
    }

    private fun removeColorScheme() {
        currentJob?.cancel()
        currentDisposable?.dispose()
        currentDisposable = null
        wrappedContext = null
        currentJob = CoroutineScope(Dispatchers.Default)
        currentJob!!.launch {
            applyColorScheme()
        }
    }

    private fun addColorScheme() {
        currentJob?.cancel()
        currentDisposable?.dispose()
        currentDisposable = null
        val job = CoroutineScope(Dispatchers.Default)
        currentJob = job
        val mediaItem = instance?.currentMediaItem
        job.launch {
            if (viewModel.lastBitmapUri?.equals(mediaItem?.mediaMetadata?.artworkUri) == true) {
                wrappedContext = makeWrappedContext(context,
                    viewModel.lastDynamicColorsOptions!!)
                applyColorScheme(false)
                return@launch
            }
            currentDisposable = context.imageLoader.enqueue(
                ImageRequest.Builder(context).apply {
                    data(mediaItem?.mediaMetadata?.artworkUri)
                    val colorAccuracy = prefs.getBoolean("color_accuracy", false)
                    if (colorAccuracy) {
                        size(256, 256)
                    } else {
                        size(16, 16)
                    }
                    allowConversionToBitmap(true)
                    scale(Scale.FILL)
                    target(onSuccess = {
                        val drawable = it.asDrawable(context.resources)
                        job.launch {
                            val bitmap = if (drawable is BitmapDrawable) drawable.bitmap else {
                                removeColorScheme()
                                return@launch
                            }
                            val options = DynamicColorsOptions.Builder()
                                    .setContentBasedSource(bitmap)
                                    .build() // <-- this is computationally expensive!
                            viewModel.lastBitmapUri = mediaItem?.mediaMetadata?.artworkUri
                            viewModel.lastDynamicColorsOptions = options

                            wrappedContext = makeWrappedContext(context, options)
                            applyColorScheme()
                        }
                    }, onError = {
                        removeColorScheme()
                    })
                    error(R.drawable.ic_default_cover)
                    allowHardware(false)
                }.build()
            )
        }
    }

    private fun makeWrappedContext(context: Context, options: DynamicColorsOptions) =
        DynamicColors.wrapContextIfAvailable(
            context,
            options
        ).apply {
            // TODO does https://stackoverflow.com/a/58004553 describe this or another bug? will google ever fix anything?
            resources.configuration.uiMode =
                context.resources.configuration.uiMode
        }.let { themeContext ->
            if (prefs.getBoolean("pureDark", false) &&
                (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            ) {
                ContextThemeWrapper(themeContext, R.style.ThemeOverlay_PureDark)
            } else themeContext
        }

    private fun updateQualityIndicators(info: AudioFormatInfo?) {
        qualityInfo = info
        updateDjDisplay()
        updateDjTicker()
    }

    private fun updateDjTicker() {
        if (djScope == null || !enableQualityInfo || instance?.isPlaying != true) {
            djTicker?.cancel()
            djTicker = null
            return
        }
        if (djTicker != null) return
        djTicker = djScope?.launch {
            while (true) {
                updateDjDisplay()
                delay(250)
            }
        }
    }

    private fun updateDjDisplay(immediate: Boolean = false) {
        val player = instance
        val duration = player?.contentDuration?.takeIf { it != C.TIME_UNSET }
            ?: player?.currentMediaItem?.mediaMetadata?.durationMs ?: C.TIME_UNSET
        val position = player?.contentPosition ?: 0L
        val showDj = djDisplayState.showDj(
            SystemClock.elapsedRealtime(), player?.isPlaying == true && djScope != null && enableQualityInfo,
            duration, position, player?.currentMediaItem?.mediaId
        )
        djText = djStatusText ?: if (djDisplayState.isFinalSectionLocked &&
            nextDjAvailable && nextDjText.isNotEmpty()
        ) {
            nextDjText
        } else {
            currentDjText
        }
        val target = if (!enableQualityInfo || player?.currentMediaItem == null) null
            else if (djStatusText != null || showDj) true else if (qualityInfo != null) false else null
        val timestampsVisibility =
            if (target == true && timestampsShareRowWithDetails) View.INVISIBLE else View.VISIBLE
        bottomSheetFullPosition.visibility = timestampsVisibility
        bottomSheetFullDuration.visibility = timestampsVisibility
        if (target == true && djText.isEmpty()) {
            djText = formatDjMetrics(null, null, player?.playbackParameters?.speed ?: 1f)
        }
        if (enableQualityInfo && player?.isPlaying == true && djScope != null) {
            requestDjMetrics()
        }
        if (target == displayedDj && !immediate) {
            if (!djTransitioning) applyDisplayedInfo(target)
            return
        }
        displayedDj = target
        bottomSheetFullQualityDetails.animate().cancel()
        djTransitioning = false
        if (immediate || djDisplayState.isFinalSectionLocked && target == true ||
            !bottomSheetFullQualityDetails.isVisible
        ) {
            bottomSheetFullQualityDetails.alpha = 1f
            applyDisplayedInfo(target)
        } else {
            djTransitioning = true
            bottomSheetFullQualityDetails.fadOutAnimation(150) {
                djTransitioning = false
                applyDisplayedInfo(displayedDj)
                if (displayedDj != null) bottomSheetFullQualityDetails.fadInAnimation(150)
            }
        }
    }

    private fun applyDisplayedInfo(showDj: Boolean?) {
        if (showDj == null) {
            bottomSheetFullQualityDetails.visibility = GONE
        } else if (showDj) {
            bottomSheetFullQualityDetails.setCompoundDrawablesRelative(null, null, null, null)
            bottomSheetFullQualityDetails.text = djText
            bottomSheetFullQualityDetails.visibility = VISIBLE
        } else {
            qualityInfo?.let(::applyQualityInfo)
            bottomSheetFullQualityDetails.visibility = VISIBLE
        }
    }

    private fun formatDjMetrics(bpm: Float?, key: String?, speed: Float): String {
        val bpmFormat = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }
        val speedFormat = NumberFormat.getNumberInstance().apply {
            minimumFractionDigits = 2
            maximumFractionDigits = 2
        }
        return context.getString(R.string.dj_metrics, bpm?.let(bpmFormat::format) ?: "--",
            key ?: "--", speedFormat.format(speed))
    }

    private fun requestDjMetrics() {
        val player = instance ?: return
        val scope = djScope ?: return
        if (djRequest != null) return
        val generation = djGeneration
        val index = player.currentMediaItemIndex
        val mediaId = player.currentMediaItem?.mediaId ?: return
        djRequest = scope.launch {
            try {
                val result = player.sendCustomCommand(
                    androidx.media3.session.SessionCommand(PlugPlaybackService.SERVICE_GET_DJ_METRICS, Bundle.EMPTY),
                    Bundle.EMPTY
                ).await()
                if (result.resultCode != SessionResult.RESULT_SUCCESS) {
                    Log.w(TAG, "DJ metrics request failed: ${result.resultCode}")
                    return@launch
                }
                val data = result.extras
                if (generation != djGeneration || instance !== player ||
                    player.currentMediaItemIndex != index || player.currentMediaItem?.mediaId != mediaId ||
                    data.getInt("index", C.INDEX_UNSET) != index || data.getString("media_id") != mediaId
                ) return@launch
                currentDjText = formatDjMetrics(
                    if (data.containsKey("bpm")) data.getFloat("bpm") else null,
                    data.getString("key"), data.getFloat("speed", 1f)
                )
                val analyzer = context.getString(
                    if (data.getString("analyzer") == "essentia") R.string.automix_analyzer_essentia
                    else R.string.automix_analyzer_existing
                )
                currentDjText = context.getString(R.string.dj_metrics_analyzer, currentDjText, analyzer)
                if (data.getBoolean("analysis_failed")) {
                    currentDjText = context.getString(R.string.dj_analysis_failed, currentDjText)
                }
                nextDjAvailable = data.getBoolean("next_available")
                nextDjText = if (nextDjAvailable) formatDjMetrics(
                    if (data.containsKey("next_bpm")) data.getFloat("next_bpm") else null,
                    data.getString("next_key"), data.getFloat("next_speed", 1f)
                ).let { context.getString(R.string.dj_metrics_analyzer, it, analyzer) } else ""
                val primaryEffect = data.getString("transition_effect")
                val effectIds = data.getStringArrayList("transition_effects").orEmpty()
                val beatmatch = data.getBoolean("beatmatch")
                val effect = (listOfNotNull(primaryEffect) + effectIds).distinct()
                    .map { context.getString(djTransitionEffectLabelResource(it)) }
                    .let { if (beatmatch) it + context.getString(R.string.transition_info_beatmatch) else it }
                    .joinToString(" + ")
                    .ifEmpty { context.getString(R.string.transition_info_no_data) }
                djStatusText = when {
                    data.getBoolean("mixing") ->
                        context.getString(R.string.transition_info_compact_active, effect)
                    data.getBoolean("mixed") ->
                        context.getString(R.string.transition_info_compact_completed, effect)
                    else -> null
                }
                updateDjDisplay()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Unable to retrieve DJ metrics", e)
            } finally {
                if (djRequest === coroutineContext[Job]) djRequest = null
            }
        }
    }

    private fun applyQualityInfo(info: AudioFormatInfo) {
        val icon = when (info.spatialFormat) {
            SpatialFormat.SURROUND_5_0,
            SpatialFormat.SURROUND_5_1,
            SpatialFormat.SURROUND_6_1,
            SpatialFormat.SURROUND_7_1 -> R.drawable.ic_surround_sound

            SpatialFormat.DOLBY_AC3,
            SpatialFormat.DOLBY_EAC3,
            SpatialFormat.DOLBY_EAC3_JOC,
            SpatialFormat.DOLBY_AC4,
            SpatialFormat.DOLBY_TRUEHD -> R.drawable.ic_dolby

            SpatialFormat.DTS,
            SpatialFormat.DTS_EXPRESS,
            SpatialFormat.DTS_HD,
            SpatialFormat.DTS_UHD -> R.drawable.ic_dts

            else -> when (info.quality) {
                AudioQuality.HIRES -> R.drawable.ic_high_res
                AudioQuality.HD -> R.drawable.ic_hd
                AudioQuality.CD -> R.drawable.ic_cd
                AudioQuality.HQ -> R.drawable.ic_hq
                AudioQuality.LOSSY -> R.drawable.ic_lossy
                else -> null
            }
        }

        val drawable = icon?.let { iconRes ->
            AppCompatResources.getDrawable(context, iconRes)?.apply {
                setBounds(0, 0, 18.dpToPx(context), 18.dpToPx(context))
            }
        }
        bottomSheetFullQualityDetails.setCompoundDrawablesRelative(drawable, null, null, null)

        bottomSheetFullQualityDetails.text = buildString {
            var hadFirst = false
            info.bitDepth?.let {
                hadFirst = true
                append("${it}bit")
            }
            if (info.sampleRate != null) {
                if (hadFirst)
                    append(" / ")
                else
                    hadFirst = true
                append("${info.sampleRate / 1000f}kHz")
            }
            if (info.sourceChannels != null) {
                if (hadFirst)
                    append(" / ")
                else
                    hadFirst = true
                append("${info.sourceChannels}ch")
            }
            info.bitrate?.let {
                if (hadFirst)
                    append(" / ")
                append("${it / 1000}kbps")
            }
        }
    }

    private suspend fun applyColorScheme(animate: Boolean = true) {
        val ctx = wrappedContext ?: context

        val colorSurface = MaterialColors.getColor(
            ctx,
            com.google.android.material.R.attr.colorSurface,
            -1
        )

        val colorOnSurface = MaterialColors.getColor(
            ctx,
            com.google.android.material.R.attr.colorOnSurface,
            -1
        )

        val colorOnSurfaceVariant = MaterialColors.getColor(
            ctx,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            -1
        )

        val colorPrimary =
            MaterialColors.getColor(
                ctx,
                androidx.appcompat.R.attr.colorPrimary,
                -1
            )

        val colorSecondary =
            MaterialColors.getColor(
                ctx,
                com.google.android.material.R.attr.colorSecondary,
                -1
            )

        val colorSecondaryContainer =
            MaterialColors.getColor(
                ctx,
                com.google.android.material.R.attr.colorSecondaryContainer,
                -1
            )

        val colorOnSecondaryContainer =
            MaterialColors.getColor(
                ctx,
                com.google.android.material.R.attr.colorOnSecondaryContainer,
                -1
            )

        val selectorBackground =
            AppCompatResources.getColorStateList(
                ctx,
                R.color.sl_check_button
            )

        val selectorFavBackground =
            AppCompatResources.getColorStateList(
                ctx,
                R.color.sl_fav_button
            )

        val backgroundProcessedColor = ColorUtils.getColor(
            colorSurface,
            ColorUtils.ColorType.COLOR_BACKGROUND_ELEVATED,
            ctx
        )

        val colorContrastFainted = ColorUtils.getColor(
            colorSecondaryContainer,
            ColorUtils.ColorType.COLOR_CONTRAST_FAINTED,
            ctx
        )

        val lyricsTextColor = androidx.core.graphics.ColorUtils.compositeColors(
            androidx.core.graphics.ColorUtils.setAlphaComponent(colorPrimary, 77),
            backgroundProcessedColor
        )

        val lyricsHighlightTlColor = androidx.core.graphics.ColorUtils.compositeColors(
            androidx.core.graphics.ColorUtils.setAlphaComponent(colorPrimary, 200),
            backgroundProcessedColor
        )

        if (animate) {

            val surfaceTransition = ValueAnimator.ofArgb(
                (background as ColorDrawable).color,
                backgroundProcessedColor
            )

            val primaryTransition = ValueAnimator.ofArgb(
                bottomSheetFullTitle.textColors.defaultColor,
                colorPrimary
            )

            val secondaryContainerTransition = ValueAnimator.ofArgb(
                bottomSheetFullControllerButton.backgroundTintList!!.defaultColor,
                colorSecondaryContainer
            )

            val onSecondaryContainerTransition = ValueAnimator.ofArgb(
                bottomSheetFullControllerButton.iconTint.defaultColor,
                colorOnSecondaryContainer
            )

            val colorContrastFaintedTransition = ValueAnimator.ofArgb(
                bottomSheetFullSlider.trackInactiveTintList.defaultColor,
                colorContrastFainted
            )

            val colorOnSurfaceTransition = ValueAnimator.ofArgb(
                bottomSheetLyricButton.iconTint.defaultColor,
                colorOnSurface
            )

            val lyricTextColorTransition = ValueAnimator.ofArgb(
                bottomSheetFullLyricView.defaultTextColor,
                lyricsTextColor
            )

            val lyricHighlightTlColorTransition = ValueAnimator.ofArgb(
                bottomSheetFullLyricView.highlightTlTextColor,
                lyricsHighlightTlColor
            )

            val loopTransition = ValueAnimator.ofArgb(
                bottomSheetLoopButton.iconTint.getColorForState(
                    bottomSheetLoopButton.drawableState, Color.RED
                ),
                selectorBackground.getColorForState(
                    bottomSheetLoopButton.drawableState, Color.RED
                )
            )

            val shuffleTransition = ValueAnimator.ofArgb(
                bottomSheetShuffleButton.iconTint.getColorForState(
                    bottomSheetShuffleButton.drawableState, Color.RED
                ),
                selectorBackground.getColorForState(
                    bottomSheetShuffleButton.drawableState, Color.RED
                )
            )

            val favoriteTransition = ValueAnimator.ofArgb(
                bottomSheetFavoriteButton.iconTint.getColorForState(
                    bottomSheetFavoriteButton.drawableState, Color.RED
                ),
                selectorFavBackground.getColorForState(
                    bottomSheetFavoriteButton.drawableState, Color.RED
                )
            )

            surfaceTransition.apply {
                addUpdateListener { animation ->
                    setBackgroundColor(
                        animation.animatedValue as Int
                    )
                    bottomSheetFullLyricView.setLyricBackgroundColor(
                        animation.animatedValue as Int
                    )
                }
                duration = BACKGROUND_COLOR_TRANSITION_SEC
            }

            primaryTransition.apply {
                addUpdateListener { animation ->
                    val progressColor = animation.animatedValue as Int
                    bottomSheetFullSlider.thumbTintList =
                        ColorStateList.valueOf(progressColor)
                    bottomSheetFullSlider.trackActiveTintList =
                        ColorStateList.valueOf(progressColor)
                    bottomSheetFullSeekBar.progressTintList =
                        ColorStateList.valueOf(progressColor)
                    bottomSheetFullSeekBar.thumbTintList =
                        ColorStateList.valueOf(progressColor)
                    bottomSheetFullLyricView.updateHighlightColor(progressColor)
                }
                duration = BACKGROUND_COLOR_TRANSITION_SEC
            }

            secondaryContainerTransition.apply {
                addUpdateListener { animation ->
                    val progressColor = animation.animatedValue as Int
                    bottomSheetFullControllerButton.backgroundTintList =
                        ColorStateList.valueOf(progressColor)
                }
                duration = BACKGROUND_COLOR_TRANSITION_SEC
            }

            onSecondaryContainerTransition.apply {
                addUpdateListener { animation ->
                    val progressColor = animation.animatedValue as Int
                    bottomSheetFullControllerButton.iconTint =
                        ColorStateList.valueOf(progressColor)
                }
                duration = BACKGROUND_COLOR_TRANSITION_SEC
            }

            colorContrastFaintedTransition.apply {
                addUpdateListener { animation ->
                    val progressColor = animation.animatedValue as Int
                    bottomSheetFullSlider.trackInactiveTintList =
                        ColorStateList.valueOf(progressColor)
                }
                duration = BACKGROUND_COLOR_TRANSITION_SEC
            }

            colorOnSurfaceTransition.apply {
                addUpdateListener { animation ->
                    val progressColor = animation.animatedValue as Int
                    bottomSheetTimerButton.iconTint =
                        ColorStateList.valueOf(progressColor)
                    bottomSheetTransitionInfoButton?.iconTint =
                        ColorStateList.valueOf(progressColor)
                    bottomSheetPlaybackSpeedButton.iconTint =
                        ColorStateList.valueOf(progressColor)
                    bottomSheetPlaylistButton.iconTint =
                        ColorStateList.valueOf(progressColor)
                    bottomSheetLyricButton.iconTint =
                        ColorStateList.valueOf(progressColor)
                    bottomSheetFullNextButton.iconTint =
                        ColorStateList.valueOf(progressColor)
                    bottomSheetFullPreviousButton.iconTint =
                        ColorStateList.valueOf(progressColor)
                    bottomSheetFullSlideUpButton.iconTint =
                        ColorStateList.valueOf(progressColor)
                }
                duration = BACKGROUND_COLOR_TRANSITION_SEC
            }

            lyricTextColorTransition.apply {
                addUpdateListener { animation ->
                    val progressColor = animation.animatedValue as Int
                    bottomSheetFullLyricView.updateTextColor(progressColor)
                }
                duration = BACKGROUND_COLOR_TRANSITION_SEC
            }

            lyricHighlightTlColorTransition.apply {
                addUpdateListener { animation ->
                    val progressColor = animation.animatedValue as Int
                    bottomSheetFullLyricView.updateHighlightTlColor(progressColor)
                }
                duration = BACKGROUND_COLOR_TRANSITION_SEC
            }

            loopTransition.apply {
                addUpdateListener { animation ->
                    val progressColor = animation.animatedValue as Int
                    bottomSheetLoopButton.iconTint = ColorStateList.valueOf(progressColor)
                }
                duration = BACKGROUND_COLOR_TRANSITION_SEC
            }

            shuffleTransition.apply {
                addUpdateListener { animation ->
                    val progressColor = animation.animatedValue as Int
                    bottomSheetShuffleButton.iconTint = ColorStateList.valueOf(progressColor)
                }
                duration = BACKGROUND_COLOR_TRANSITION_SEC
            }

            favoriteTransition.apply {
                addUpdateListener { animation ->
                    val progressColor = animation.animatedValue as Int
                    bottomSheetFavoriteButton.iconTint = ColorStateList.valueOf(progressColor)
                }
                duration = BACKGROUND_COLOR_TRANSITION_SEC
            }

            withContext(Dispatchers.Main) {
                surfaceTransition.start()
                primaryTransition.start()
                secondaryContainerTransition.start()
                onSecondaryContainerTransition.start()
                colorContrastFaintedTransition.start()
                colorOnSurfaceTransition.start()
                lyricTextColorTransition.start()
                lyricHighlightTlColorTransition.start()
                loopTransition.start()
                shuffleTransition.start()
                favoriteTransition.start()

                // Note: Animator.addListener isn't thread-safe on all Android versions, ensure we
                // stay on the main thread to avoid crashes.
                surfaceTransition.awaitEnd()
                primaryTransition.awaitEnd()
                secondaryContainerTransition.awaitEnd()
                onSecondaryContainerTransition.awaitEnd()
                colorContrastFaintedTransition.awaitEnd()
                colorOnSurfaceTransition.awaitEnd()
                lyricTextColorTransition.awaitEnd()
                lyricHighlightTlColorTransition.awaitEnd()
                loopTransition.awaitEnd()
                shuffleTransition.awaitEnd()
                favoriteTransition.awaitEnd()
            }
        }

        currentJob = null
        postOnAnimation {
            setBackgroundColor(backgroundProcessedColor)
            bottomSheetFullLyricView.setLyricBackgroundColor(backgroundProcessedColor)
            bottomSheetFullTitle.setTextColor(
                colorPrimary
            )
            bottomSheetFullSubtitle.setTextColor(
                colorSecondary
            )
            bottomSheetFullControllerButton.backgroundTintList =
                ColorStateList.valueOf(colorSecondaryContainer)
            bottomSheetFullControllerButton.iconTint =
                ColorStateList.valueOf(colorOnSecondaryContainer)

            bottomSheetFullSlider.thumbTintList =
                ColorStateList.valueOf(colorPrimary)
            bottomSheetFullSlider.trackActiveTintList =
                ColorStateList.valueOf(colorPrimary)
            bottomSheetFullSeekBar.progressTintList =
                ColorStateList.valueOf(colorPrimary)
            bottomSheetFullSeekBar.thumbTintList =
                ColorStateList.valueOf(colorPrimary)
            bottomSheetFullSlider.trackInactiveTintList =
                ColorStateList.valueOf(colorContrastFainted)
            TextViewCompat.setCompoundDrawableTintList(
                bottomSheetFullQualityDetails,
                ColorStateList.valueOf(colorOnSurfaceVariant)
            )
            bottomSheetFullQualityDetails.setTextColor(
                colorOnSurfaceVariant
            )
            bottomSheetFullLyricView.updateTextColor(
                lyricsTextColor,
                colorPrimary,
                lyricsHighlightTlColor,
            )
            inlineLyricView?.apply {
                updateTextColor(lyricsTextColor, colorPrimary, lyricsHighlightTlColor)
                setCustomActiveColor(colorPrimary)
            }

            bottomSheetTimerButton.iconTint =
                ColorStateList.valueOf(colorOnSurface)
            bottomSheetTransitionInfoButton?.iconTint =
                ColorStateList.valueOf(colorOnSurface)
            bottomSheetPlaybackSpeedButton.iconTint =
                ColorStateList.valueOf(colorOnSurface)
            bottomSheetPlaylistButton.iconTint =
                ColorStateList.valueOf(colorOnSurface)
            bottomSheetShuffleButton.iconTint =
                selectorBackground
            bottomSheetLoopButton.iconTint =
                selectorBackground
            bottomSheetLyricButton.iconTint =
                ColorStateList.valueOf(colorOnSurface)
            bottomSheetFavoriteButton.iconTint =
                selectorFavBackground

            bottomSheetFullNextButton.iconTint =
                ColorStateList.valueOf(colorOnSurface)
            bottomSheetFullPreviousButton.iconTint =
                ColorStateList.valueOf(colorOnSurface)
            bottomSheetFullSlideUpButton.iconTint =
                ColorStateList.valueOf(colorOnSurface)

            bottomSheetFullPosition.setTextColor(
                colorOnSurfaceVariant
            )
            bottomSheetFullDuration.setTextColor(
                colorOnSurfaceVariant
            )
        }
    }

    private suspend fun ValueAnimator.awaitEnd() {
        if (!isStarted)
            return
        val waiter = CompletableDeferred<Unit>()
        doOnEnd {
            waiter.complete(Unit)
        }
        if (!isStarted)
            return
        waiter.await()
    }

    @SuppressLint("NotifyDataSetChanged")
    override fun onMediaItemTransition(
        mediaItem: MediaItem?,
        reason: Int
    ) {
        djGeneration++
        djRequest?.cancel()
        djRequest = null
        djText = ""
        currentDjText = ""
        nextDjText = ""
        nextDjAvailable = false
        djStatusText = null
        djDisplayState.reset()
        updateDjDisplay(immediate = true)
        if (instance?.mediaItemCount != 0) {
            bottomSheetFullCover.dispose()
            bottomSheetFullCover.loadNoPlaceholder(mediaItem?.mediaMetadata?.artworkUri) {
                scale(Scale.FILL)
                error(R.drawable.ic_default_cover)
            }
            if (DynamicColors.isDynamicColorAvailable() &&
                prefs.getBooleanStrict("content_based_color", true)
            ) {
                addColorScheme()
            }
            bottomSheetFullTitle.setTextAnimation(
                mediaItem?.mediaMetadata?.title ?: "",
                skipAnimation = firstTime
            )
            bottomSheetFullSubtitle.setTextAnimation(
                mediaItem?.mediaMetadata?.artist ?: context.getString(R.string.unknown_artist),
                skipAnimation = firstTime
            )
            updateDuration()
        } else {
            bottomSheetFullCover.dispose()
        }
    }

    override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
        val isHeart = (mediaMetadata.userRating as? HeartRating)?.isHeart == true
        if (bottomSheetFavoriteButton.isChecked != isHeart) {
            bottomSheetFavoriteButton.removeOnCheckedChangeListener(this)
            bottomSheetFavoriteButton.isChecked =
                (mediaMetadata.userRating as? HeartRating)?.isHeart == true
        }
        bottomSheetFavoriteButton.addOnCheckedChangeListener(this) // see onCheckedChanged
    }

    private fun updateDuration() {
        val duration = instance?.contentDuration?.let { if (it == C.TIME_UNSET) null else it }
            ?: instance?.currentMediaItem?.mediaMetadata?.durationMs
        if (duration != null && duration.toInt() != bottomSheetFullSeekBar.max) {
            bottomSheetFullDuration.setTextAnimation(
                CalculationUtils.convertDurationToTimeStamp(duration)
            )
            val position =
                CalculationUtils.convertDurationToTimeStamp(instance?.currentPosition ?: 0)
            if (!isUserTracking) {
                bottomSheetFullSeekBar.max = duration.toInt()
                bottomSheetFullSeekBar.progress = instance?.currentPosition?.toInt() ?: 0
                bottomSheetFullSlider.valueTo = duration.toFloat().coerceAtLeast(1f)
                bottomSheetFullSlider.value =
                    min(instance?.currentPosition?.toFloat() ?: 0f, bottomSheetFullSlider.valueTo)
                bottomSheetFullPosition.text = position
            }
            bottomSheetFullLyricView.updateLyricPositionFromPlaybackPos()
        }
    }

    private fun setupInlineLyrics() {
        val box = findViewById<View>(R.id.inline_lyrics_box) ?: return
        val view = box.findViewById<NewLyricsView>(R.id.inline_lyric_view) ?: return
        inlineLyricsAllowed = resources.configuration.smallestScreenWidthDp >= 600 &&
                resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        inlineLyricsBox = box
        inlineLyricView = view
        view.instance = object : NewLyricsView.Callbacks {
            override fun getCurrentPosition(): ULong =
                instance?.currentPosition?.coerceAtLeast(0L)?.toULong() ?: 0uL

            override fun isPlaying() = instance?.isPlaying == true

            override fun speed() = instance?.playbackParameters?.speed ?: 1f

            override fun destroy() {}
        }
        view.isVerticalScrollBarEnabled = false
        view.setInlineStyle(1.3f, 1.25f)
        box.findViewById<View>(R.id.inline_lyrics_tap).setOnClickListener {
            ViewCompat.performHapticFeedback(it, HapticFeedbackConstantsCompat.CONTEXT_CLICK)
            lyricsOpenedFromBox = true
            bottomSheetFullLyricView.morphIn(box)
        }
    }

    /** Closes the full lyrics view, shrinking back into the inline box if it was opened from it. */
    fun closeLyrics() {
        val box = inlineLyricsBox
        val lyricView = bottomSheetFullLyricView
        if (lyricsOpenedFromBox && box != null && box.isVisible && box.width > 0 &&
            lyricView.isVisible
        ) {
            lyricView.morphOut(box)
        } else {
            lyricView.fadOutAnimation(LYRIC_FADE_TRANSITION_SEC)
        }
        lyricsOpenedFromBox = false
    }

    private fun updateInlineLyrics(
        lyrics: SemanticLyrics?,
        attribution: SpicyLyricsAttribution?
    ) {
        val view = inlineLyricView ?: return
        val synced = inlineLyricsAllowed && lyrics is SemanticLyrics.SyncedLyrics
        view.updateLyrics(if (synced) lyrics else null)
        view.updateAttribution(attribution)
        inlineLyricsBox?.isVisible = synced
    }

    override fun onCheckedChanged(button: MaterialButton?, isChecked: Boolean) {
        instance?.currentMediaItem?.let { song ->
            val entry = Entry.ofMediaItem(song)
            if (entry != null)
                activity.markIsFavoriteStatus(listOf(entry), isChecked)
        }
        bottomSheetFavoriteButton.removeOnCheckedChangeListener(this) // see onMediaMetadataChanged
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int
    ) {
        positionRunnable.run()
        updateDjDisplay()
    }

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        bottomSheetShuffleButton.isChecked = shuffleModeEnabled
    }

    override fun onRepeatModeChanged(repeatMode: Int) {
        when (repeatMode) {
            Player.REPEAT_MODE_ALL -> {
                bottomSheetLoopButton.isChecked = true
                bottomSheetLoopButton.icon =
                    AppCompatResources.getDrawable(context, R.drawable.ic_repeat)
            }

            Player.REPEAT_MODE_ONE -> {
                bottomSheetLoopButton.isChecked = true
                bottomSheetLoopButton.icon =
                    AppCompatResources.getDrawable(context, R.drawable.ic_repeat_one)
            }

            Player.REPEAT_MODE_OFF -> {
                bottomSheetLoopButton.isChecked = false
                bottomSheetLoopButton.icon =
                    AppCompatResources.getDrawable(context, R.drawable.ic_repeat)
            }
        }
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        onPlaybackStateChanged(instance?.playbackState ?: Player.STATE_IDLE)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        updateDjDisplay()
        updateDjTicker()
        if (instance?.isPlaying == true) {
            if (bottomSheetFullControllerButton.getTag(R.id.play_next) as Int? != 1) {
                bottomSheetFullControllerButton.icon =
                    AppCompatResources.getDrawable(
                        wrappedContext ?: context,
                        R.drawable.play_anim
                    )
                bottomSheetFullControllerButton.background =
                    AppCompatResources.getDrawable(context, R.drawable.bg_play_anim)
                bottomSheetFullControllerButton.icon.startAnimation()
                bottomSheetFullControllerButton.background.startAnimation()
                bottomSheetFullControllerButton.setTag(R.id.play_next, 1)
            }
            if (!isUserTracking) {
                progressDrawable.animate = true
            }
            if (!runnableRunning) {
                runnableRunning = true
                handler.postDelayed(positionRunnable, SLIDER_UPDATE_INTERVAL)
            }
            bottomSheetFullCover.startRotation()
        } else if (playbackState != Player.STATE_BUFFERING) {
            if (bottomSheetFullControllerButton.getTag(R.id.play_next) as Int? != 2) {
                bottomSheetFullControllerButton.icon =
                    AppCompatResources.getDrawable(
                        wrappedContext ?: context,
                        R.drawable.pause_anim
                    )
                bottomSheetFullControllerButton.background =
                    AppCompatResources.getDrawable(context, R.drawable.bg_pause_anim)
                bottomSheetFullControllerButton.icon.startAnimation()
                bottomSheetFullControllerButton.background.startAnimation()
                bottomSheetFullControllerButton.setTag(R.id.play_next, 2)
                bottomSheetFullCover.stopRotation()
            }
            if (!isUserTracking) {
                progressDrawable.animate = false
            }
        }
    }

    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
        updateDjDisplay()
    }

    // https://developer.android.com/media/implement/surfaces/pause-and-resume-media-playback-with-spacebar
    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        //androidx.media3.common.util.Log.e("hi","$keyCode") TODO this method is no-op, but why?
        return when (keyCode) {
            KeyEvent.KEYCODE_SPACE -> {
                instance?.playOrPause(); true
            }

            KeyEvent.KEYCODE_DPAD_LEFT -> {
                instance?.seekToPrevious(); true
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                instance?.seekToNext(); true
            }

            else -> super.onKeyUp(keyCode, event)
        }
    }

    private val positionRunnable = object : Runnable {
        override fun run() {
            updateDuration() // TODO: figure out which callback this can be put in.
            val position =
                CalculationUtils.convertDurationToTimeStamp(instance?.currentPosition ?: 0)
            if (!isUserTracking) {
                bottomSheetFullSeekBar.progress = instance?.currentPosition?.toInt() ?: 0
                bottomSheetFullSlider.value =
                    min(instance?.currentPosition?.toFloat() ?: 0f, bottomSheetFullSlider.valueTo)
                bottomSheetFullPosition.text = position
            }
            bottomSheetFullLyricView.updateLyricPositionFromPlaybackPos()
            inlineLyricView?.updateLyricPositionFromPlaybackPos()
            if (instance?.isPlaying == true && runnableRunning) {
                handler.postDelayed(this, SLIDER_UPDATE_INTERVAL)
            } else {
                runnableRunning = false
            }
        }
    }

    class MyViewModel : ViewModel() {
        var lastBitmapUri: Uri? = null
        var lastDynamicColorsOptions: DynamicColorsOptions? = null
    }

}

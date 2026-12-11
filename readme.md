# Plug — Local Music Player with AI-Assisted AutoMix

Plug is a local-first Android music player (a fork of [Gramophone](https://github.com/FoedusProgramme/Gramophone), GPLv3-or-later) focused on smooth transitions, deterministic audio processing and transparent playback diagnostics.

**Current version:** v2.1.2 (`versionCode 25`) · **Minimum Android:** 10 (`minSdk 29`) · **compileSdk:** 37

See [RELEASE_NOTES.md](RELEASE_NOTES.md) for what changed in each release.

---

## Community & Acknowledgments

• Official Discord Community (Submit & Review .ttml Lyrics): https://discord.gg/C3Mn37vrVq
• Acknowledgments: Mobile TTML editor workflow inspired by spicylyrics/ttml-tool (AGPL-3.0).

## AutoMix

AutoMix runs **two Media3 ExoPlayer decks** (ExoPlayer 1.10.1, one `MediaSession`) that decode independently; Android's audio output mixes them. There is no shared master PCM bus or master limiter, except for the stem path (below). Each deck's `AudioProcessor` chain is: optional PCM tap → ReplayGain → AGC → Bass Boost → DJ transition processor (EQ / filter / echo / reverb) → seek declick → Media3 Sonic (speed).

### Beat grid

* **Native C++ Beat Grid engine** (`app/src/main/cpp/beatgrid`, JNI) analyses tracks in the background. Results are stored in a Room database (`beat_grids`), alongside the older `track_analysis.db` (`SQLiteOpenHelper`: `analysis`, `beat_grid`, `loudness`, `energy`).
* **Manual Beat Grid Editor:** rolling ±15 s waveform, touch-drag offset scrubbing, Tap Tempo and a metronome click. Edits are stored with `isManualOverride` and are never overwritten by re-analysis.
* **Minimum beat-grid confidence** (`automix_min_beat_grid_confidence`): slider 0.10–0.95 (default 0.30). Tracks below it use a normal crossfade instead of beatmatching.
* Beatmatch (`automix_beatmatch_enabled`, on by default) aligns tempo and phase via `BeatPhaseAligner`, supports half/double time and bypasses beatmatching during Vinyl Brake.

### AiTransitionDirector & Adaptive Transition Curves

`AiTransitionDirector` chooses four independent, colour-coded effect categories per transition and records its reasons in the transition info sheet. Curves are precomputed shortly before the transition from both tracks' band envelopes and rebased to the exact beat clock.

| Colour | Category | Examples |
| --- | --- | --- |
| Cyan | Volume | S-curve, overlap, centre cut, beat-grid-locked fades and gates |
| Yellow | EQ | Bass-swap, 3-band fade, bass cuts |
| Magenta | Filter | Exponential high-pass / low-pass sweeps |
| White | Time FX | Beat-synced echo, delay and reverb |

### Dual-Waveform Transition Overlay

A live overlay shows outgoing and incoming multi-band waveforms with the colour-coded curves. It is full-screen in portrait and constrained to the left pane in landscape.

### Loudness, AGC, Bass Boost, Energy Matching

* BS.1770 loudness matching (`automix_loudness_matching`, off) and deck-chain AGC (`automix_agc`, off).
* Bass Boost (`automix_bass_boost`, off; gain 0–12 dB, default 4; corner 40–250 Hz, default 100).
* Energy matching (`automix_energy_matching`, off) lengthens overlap up to 1.5× when energy rises by more than 6 dB or drops by more than 9 dB. It owns only `TRANSITION_DURATION`.
* `AutoMixEffectArbitration.kt` declares which effects own which parameters and their compatibility. Other settings: `automix_enabled` (off), `automix_fade_curve_intensity`, `automix_loop_transition_beats` (default 4).

### HTDemucs 4-Stem separation (opt-in)

* Model `htdemucs_fp16weights.onnx` (**~165 MB**, SHA-256-verified download, disk cache) via ONNX Runtime with XNNPACK. Stems: Vocals, Drums, Bass, Other (16-bit 44.1 kHz stereo).
* Requires at least 2 GB free RAM; devices with under 5 GB total RAM or flagged low-RAM are excluded.
* The summed stems get −4.5 dB headroom and a soft limiter.
* Enabled with `automix_stem_transitions` (off by default). See [`app/AUTOMIX.md`](app/AUTOMIX.md).

### Native / DSP components

`hificore` (C++ audio/USB library), `misc/alacdecoder`, the native beat-grid engine, ONNX Runtime for stems and an opt-in Essentia JNI analyzer (AGPL; off by default). Fades, BS.1770, AGC, Bass Boost and energy bands are pure Kotlin.

---

## Lyrics & UI

* **Tablet landscape inline lyrics:** on `sw600dp` wide-landscape layouts, synced lyrics display inline beside the player, with a seamless bounds-morph transition when expanding to full lyrics.
* Inline and full-screen lyrics share the `NewLyricsView` with unified spring physics.
* **Material You** solid-surface Now Playing design.
* UI is Views plus Jetpack Compose (Material 3), Coil for artwork, and an Audio Quality Info sheet driven by `TransitionExplanationEngine`.
* Optional Spicy Lyrics online lookup is disabled by default.
• 4-Step Synced Lyrics Waterfall: Fetches word-by-word (TTML) and line-by-line (LRC) lyrics automatically in priority order:
	1. Plug Community Server (with Maker & Uploader attribution)
	2. Spicy Lyrics Community
	3. Spicy Lyrics Commercial
	4. LRCLIB
• Built-in Native Mobile TTML Editor: Create, edit, segment, and word-sync .ttml karaoke files directly on your phone or tablet—supporting multi-language auto-segmentation, Performer 1 / Performer 2 / BG Lyrics, batch timing tools, live NewLyricsView preview, and one-tap community submission.

---

## Building

Requirements: JDK 21, Android SDK Platform 37, Android NDK, CMake 3.22.1, and Git submodules. `minSdk` is 29 (Android 10).

```sh
git clone --recurse-submodules https://github.com/FoedusProgramme/Gramophone.git
cd Gramophone
./gradlew :app:assembleDebug
./gradlew test
```

Use `.\gradlew.bat` on Windows.

### `package.properties`

The repository-root `package.properties` configures the build; any key can be overridden with `-P<key>=<value>`.

| Key | Purpose |
| --- | --- |
| `releaseType` | Required; the tracked default is `SelfBuilt` |
| `appIdOverride` | Optional application ID override |
| `versionNameSuffixOverride` | Optional version suffix (otherwise the short git hash) |
| `AKANE_RELEASE_STORE_FILE`, `AKANE_RELEASE_STORE_PASSWORD`, `AKANE_RELEASE_KEY_ALIAS`, `AKANE_RELEASE_KEY_PASSWORD` | Primary release signing key |
| `AKANE2_RELEASE_*` (same four suffixes) | Secondary signing key, selected with `-Psigning2` |

Do not commit keystore paths or passwords; pass them with `-P` or keep them in an untracked local copy of `package.properties`. Release APKs are named `Plug-<versionName><suffix>`.

---

## Known limitations

* Acoustic behaviour (fades, loop boundaries, loudness trims, stems) is covered by unit tests but still needs listening verification on physical devices.
* Beat Loop and Loop Transition use Media3 `seekTo` on a ~25 ms tick, so loop boundaries are not sample-accurate.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

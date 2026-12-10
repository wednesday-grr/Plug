# Plug Release Notes

## v2.1.1 (`versionCode = 25`)

Adds an adaptive, beat-aware transition director, 4-stem HTDemucs separation, a native beat-grid engine with a manual editor, a live transition overlay and inline synced lyrics on wide tablets.

> Minimum supported Android version: **Android 10 (`minSdk 29`)**.

### AiTransitionDirector & Adaptive Transition Curves

`AiTransitionDirector` picks four independent, colour-coded effect categories for each transition (volume, EQ, filter, time) and records the reasons for every choice in the transition info sheet. Curves are **precomputed** shortly before the transition (about 3 s lookahead, cached per outgoing/incoming track and start time) from the decoded band envelopes of both tracks, then rebased onto the exact beat clock at the real start.

| Colour | Category | Examples |
| --- | --- | --- |
| Cyan | Volume | Equal-power S-curve, overlap, centre cut, cut-in/fade-out, bar-stepped and beat-grid-locked fades and gates, downbeat cut |
| Yellow | EQ | Bass-swap (start / centre / end), smooth 3-band fade, quick/long bass cut, bass fade-out |
| Magenta | Filter | Exponential low-pass / high-pass sweeps (in, out, or both) with adaptive slope (sweep early or late) |
| White | Time FX | Beat-synced echo / delay (1/2, 3/4, 1 beat) and reverb, with ring-out tails |

Adaptive shaping includes volume ducking around incoming vocal entry, bass anchoring on the bar where incoming bass arrives, filter slope and echo scaling.

### HTDemucs 4-Stem Separation

Replaces the earlier Spleeter 2-stem model.

* Model: `htdemucs_fp16weights.onnx` (~165 MB, fp16-stored weights, SHA-256-verified opt-in download, disk-cached stems).
* Stems: **Vocals / Drums / Bass / Other**, 16-bit 44.1 kHz stereo.
* Runtime: ONNX Runtime with **XNNPACK** when available, at background priority.
* Safety gates: separation runs only with at least **2 GB of free RAM** (and not in a low-memory state); devices with under 5 GB total RAM, or flagged low-RAM, are excluded.
* Output: **-4.5 dB** summing headroom plus a transparent tanh-style soft limiter on the summed stems.

### Native C++ Beat Grid Engine & Manual Beat Grid Editor

* New native C++ beat-grid analyzer (`app/src/main/cpp/beatgrid`) feeding the AutoMix beatmatch and transition planning, with results stored per track.
* **Interactive Manual Beat Grid Editor**: rolling **±15 s** waveform, touch-drag offset scrubbing, **Tap Tempo**, and an audible metronome click for verification.
* Manual edits are saved with an `isManualOverride` flag in the Room-backed beat-grid store, so background re-analysis never overwrites them.
* New **Minimum beat-grid confidence** setting (`automix_min_beat_grid_confidence`): slider from **0.10 to 0.95** (default 0.30). Tracks scoring below it fall back to a normal crossfade.

### Live Dual-Waveform Transition Overlay

* Shows the outgoing and incoming tracks as multi-band (low / mid / high) waveforms with the live, colour-coded transition curves drawn over them.
* **Portrait:** full-screen overlay.
* **Landscape:** constrained to the left pane so the rest of the player stays usable.

### Tablet Wide-Landscape Inline Synced Lyrics

* On `sw600dp` wide-landscape layouts, synced lyrics display inline beside the player.
* Seamless **bounds-morph** transition when expanding the inline lyrics to full view.
* Inline and full-screen lyrics share a unified `NewLyricsView` with the same spring physics.
* Now Playing uses **Material You** solid-surface styling (the reflection backdrop was removed).

### Upgrade notes

* The HTDemucs model downloads on demand when stem transitions are enabled; stem transitions remain off by default.

---

## v2.0.1-preview

AutoMix Phases A–E: Exponential and S-curve fades with intensity control, BS.1770 loudness matching, deck-chain AGC, Bass Boost, energy-aware overlap scaling (up to 1.5× when energy rises by more than 6 dB or drops by more than 9 dB), beatmatch with `BeatPhaseAligner` and safe crossfade fallback, a parameter arbitration registry, and real-time explanations in the Audio Quality Info sheet. Phases F–H added opt-in stem separation (Spleeter 2-stem at the time).

v2.1.2


Native Mobile TTML Lyrics Editor

• Built-in Touch-First Lyrics Editor (LyricsEditorActivity): Accessible directly from the Full Lyrics View toolbar and the Track Details sheet (tap album cover). Automatically suspends AutoMix speed ramping and prevents track auto-advance while editing.
• Smart Auto-Segmentation & Text Preparation:
	• Multi-language word and syllable segmentation powered by ICU BreakIterator (Thai, CJK, and Latin/English syllable splitting) that preserves explicit whitespace chips and carries over existing LRC or word-level timings.
	• Automatic extraction of parenthesized (...) phrases into indented BG Lyrics lines (ttm:role="x-bg") attached to the preceding main line.
	• Automatic hyphen attachment (word-), section headers ([Verse], [Chorus], [Bridge]), and vocal role assignment (Performer 1, Performer 2, and BG Lyrics across performers).
• Precision 3-Button Word Sync (Start Word, Next Word, End Word):
	• Ergonomic touch sync bar with Undo Step, Snap to Playhead, Clear Line, and Clear All Timings (with confirmation).
	• Interactive [begin → end] millisecond badges beneath every word chip with ±10ms and ±50ms fine-tune nudge controls.
• Batch Timing Tools & Auto-Break Insertion:
	• Includes Global Shift (±ms), proportional Time Stretch, long-press Copy / Paste Section Timings, and Auto-Insert ... Breaks for instrumental gaps of 5 seconds or longer (automatically skipped during sync and validation).
• Live Karaoke Preview & Direct Community Submission:
	• Real-time 60fps frame-clock preview rendered through NewLyricsView with independent BG lyric activation.
	• Pre-submit validator that permits natural vocal overlaps while blocking inverted timestamps (endMs < startMs).
	• Exports standard Apple Music / AMLL schema .ttml files and submits directly to the Plug Community Server with Maker credit.

Plug Community Lyrics Server & 4-Step Waterfall

• 4-Source Lyrics Waterfall: Added PlugCommunityClient as the top-priority lyrics source (Plug Community → Spicy Community → Spicy Commercial → LRCLIB), featuring dual Maker and Uploader attribution.

Core Audio & Playback

• Continued stability and performance refinements across the 4-Stem AI Separation engine, Native C++ BeatGrid/BPM analyzer, and tablet landscape player layout.

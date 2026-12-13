# TTML and DFXP cue parser

The Windows pilot sends one TTML document per JNI call. Rust extracts cue
paragraphs, parses clock, frame and offset timestamps, and normalizes cue text.
Frame clocks retain the original 30 fps assumption and missing or invalid end
times retain the original three-second duration. This is the player's cue
extraction path. Subtitle rendering and auto-sync use their existing paths.

The Kotlin parser remains available for missing libraries, unrepresentable
input, the Kotlin launcher and mobile platforms. The fixtures record Kotlin
behavior on normal and malformed documents, including timing overflow,
Unicode, line breaks, default durations and stable cue ordering.

# Subtitle auto-sync banded cue matcher

The Windows pilot searches one seeded cue-alignment band in Rust, including
cue grouping and skips. Kotlin prepares transformed times and band centers,
validates confidence, and applies cue timing. Rust preserves the transition
order and group scoring, polls cancellation between row blocks, and sends
only the resulting path to Kotlin.

If the best terminal cost is tied, the Rust library asks Kotlin to run the
original matcher, preserving its JVM HashMap tie behavior. The same Kotlin
implementation covers missing native libraries, unsupported input sizes,
the Kotlin launcher and mobile platforms.

The corpus checks stable path order, exact binary64 costs, group shapes,
invalid timelines and terminal ties against Kotlin.

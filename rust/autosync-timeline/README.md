# Subtitle activity timeline preparation

The Windows pilot batches a cue timeline into one Rust call per scale and bin
size. It checks and scales timestamp ranges, marks active bins in packed words,
and produces the prefix counts and active bounds consumed by auto-sync.

For unscaled subtitles with at least 768 cues, one call now shares timestamp
normalization across the 500 ms and 100 ms timelines and returns the sorted cue
starts. Shorter lists continue to use the single-resolution builder.
Kotlin remains the fallback. The scorer and downstream alignment rules are
shared. Neither path retains a separate boolean or active-index array.

Kotlin/JVM timestamp rounding, interval clipping, trailing empty bins and
overlapping cue ranges are verified against the recorded Kotlin output.

# Subtitle auto-sync coarse offset scoring

The Windows Rust pilot computes coarse overlap scores on packed activity timelines
in batches of up to 512 offsets. Both the delay-only search and the coarse
frame-rate search consume the same ascending sequence of scores as Kotlin.
No-overlap offsets are skipped. Native errors or missing libraries return to
Kotlin, and the caller still checks cancellation at its original intervals.

Kotlin continues to build the timelines, rank scores, refine the winning range,
check confidence, fit individual cues and apply the correction. Mobile
platforms and the Kotlin launcher use Kotlin scoring throughout.

The fixture corpus checks binary64 scores against Kotlin, including sparse and
dense timelines, empty windows, signed offsets and boundaries around 64 bits.

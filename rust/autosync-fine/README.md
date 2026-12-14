# Subtitle auto-sync fine offset refinement

The Windows pilot scores nearby 100 ms offsets and breaks near-ties by counting
cue start agreement. The native path reuses the packed activity overlap scorer,
prepares scaled cue starts once per search, and preserves offset order.
Cancellation is polled between small batches. Kotlin remains the fallback
and still validates alignment confidence and applies the correction.

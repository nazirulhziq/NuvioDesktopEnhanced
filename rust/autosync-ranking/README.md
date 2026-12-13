# Subtitle auto-sync coarse transform selection

Rust ranks the compact score sweeps, preserving the first maximum in scan order,
the score margin over the next distinct timing transform, and the contiguous
near-best range used by fine search. Scores and candidate ranges still come
from the existing coarse scorer. Kotlin retains confidence checks, fine search,
cue matching and timing application.

The compact score sweeps replace the previous object per scored offset in both
launch modes. The Kotlin selector keeps the same fallback path if Rust cannot
run. The Windows pilot uses Kotlin for sweeps with more than 8,192 score slots,
where copying score arrays across JNI was slower in the local benchmark.
Tests exercise ties across scales, gaps, plateau limits and signed offsets.

# autosync-cue-centers

Computes the search centers for a seeded subtitle alignment. The Windows pilot passes the full timestamp batch through JNI. The generated dispatcher supports comparison against the original Kotlin behavior.

## Functions

- `cueCentersForParity` (`CueMatchCenters.kt:22`)

## Loop

```sh
rust-anything record .   # record what the Kotlin code does
rust-anything build .    # build the shared library
rust-anything diff .     # run the recorded cases against Rust
rust-anything shadow .   # run both in the app, log mismatches
rust-anything gate .     # fmt, clippy, tests, unsafe, API, diff
```

# Desktop M3U parser pilot

This pilot parses an entire M3U channel list in one JNI call. Kotlin still handles downloading, EPG URL discovery, playlist labels, and the final channel models. Kotlin is the default on every platform and serves as the desktop fallback.

## Run from a desktop development build

1. Run `cargo build --release --locked` in this directory.
2. Include this crate's `target/release` in the desktop JVM's `java.library.path`.
3. Choose a JVM property below.

| JVM property | Behavior |
| --- | --- |
| `-Dnuvio.m3u.rust=shadow` | Compare both results and display Kotlin's channels. Log the first discrepancy without the playlist text. |
| `-Dnuvio.m3u.rust=on` | Use the Rust result when available. Use Kotlin if the library is unavailable or Rust declines the playlist. |
| Property unset | Use Kotlin. |

Lenient or numeric `EXTHTTP` data, invalid percent encoding or UTF-16, and ambiguous Unicode header names can trigger Kotlin fallback. The pilot is exercised from source. Current installers omit the native library.

## Verify and monitor

The cases in `cases.jsonl` were recorded from the Kotlin implementation. From this directory, run `rust-anything diff .` and `rust-anything gate .` with the Kotlin compiler and JDK plus the application's Kotlin model classes, Ktor HTTP, and Kotlin serialization on the JVM classpath. `benchmark/inputs.jsonl` contains the source fixtures for re-recording.

`benchmark/M3uBenchmark.kt` exercises the actual desktop parser and the native library. Its `verify` mode accepts the fixture file. Its `benchmark` mode accepts a generated channel count. Compare the same inputs with Kotlin and Rust, including the conversion back into Nuvio channel models.

For real playlists, compare refresh time, peak CPU and memory, channel count, and whether specific channels still open. Sample playlists with custom user agents, referrers, Kodi options, duplicate URLs, and non-ASCII names. Shadow mode is useful for correctness checks. Measure performance in Kotlin-only and Rust modes separately.

## Windows pilot measurements

Each entry is the median of three separate JVM runs. Parse time covers building Nuvio channel models from the playlist text. Peak memory is the JVM process working-set high-water mark.

| Synthetic playlist | Kotlin parse | Rust parse | Kotlin peak memory | Rust peak memory |
| --- | ---: | ---: | ---: | ---: |
| 500 channels | 7.95 ms | 4.35 ms | 96 MiB | 72 MiB |
| 30,000 channels | 191 ms | 190 ms | 310 MiB | 248 MiB |

The large playlist's peak memory varied across runs. These measurements leave out the download and UI rendering stages. Rust timings include the JNI call and decoding its result into Kotlin channel models.

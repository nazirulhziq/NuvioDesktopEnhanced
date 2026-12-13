# SRT subtitle cue parser

The Windows portable pilot can parse one complete SRT subtitle document in Rust.
Nuvio still detects subtitle formats and normalizes line endings in Kotlin. VTT,
ASS, TTML, Android and iOS use Kotlin. A missing DLL or an unsupported native
response returns to the original Kotlin SRT parser.

The portable Rust launcher enables the pilot with `nuvio.srt.rust=on`. The Kotlin
launcher uses the original parser. In the portable Windows app, the native DLL
sits next to the Compose application JARs in the app directory.

`inputs.jsonl` contains SRT fixtures and `cases.jsonl` records the original output.
To re-record, set the Kotlin compiler on PATH and put the desktop application JAR
with SubtitleSyncCue on the Kotlin compilation classpath. Run the rust-anything
record, build, diff and gate commands from this crate directory.

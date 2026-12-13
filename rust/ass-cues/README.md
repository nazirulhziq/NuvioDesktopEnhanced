# ASS and SSA cue parser

The Windows pilot parses one ASS or SSA document per JNI call. Rust handles
the Events section, custom Format columns, dialogue timing and text cleanup.
Cue order and the original three-second default for invalid or missing end
times are preserved. This is Nuvio's cue extraction path. The video engine
continues to render the original styled subtitles.

The normal Kotlin parser remains available for unsupported native inputs,
missing libraries, the Kotlin launcher and mobile platforms.

Record parity cases from the Kotlin ASS parser using a classpath that exposes
the original timestamp and text normalization helpers. The fixture corpus
covers conventional and custom Formats, whitespace, line endings, Unicode
case matching, dialogue escapes, and malformed rows.

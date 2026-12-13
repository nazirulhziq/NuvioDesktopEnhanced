# WebVTT cue parser

The Windows test launcher enables native parsing of one WebVTT document at a time.
Kotlin detects the file format and normalizes input before calling Rust. The original
Kotlin parser handles mobile platforms, the Kotlin test mode, and native failures.

The native parser uses the same timing, text normalization, and cue encoding as
the SRT pilot. WebVTT retains its own cue and metadata handling.

The fixtures in inputs.jsonl include cue identifiers, metadata blocks, whitespace,
overlapping cues and malformed timings. The recorded cases compare each cue's
start time, end time and text with Kotlin.

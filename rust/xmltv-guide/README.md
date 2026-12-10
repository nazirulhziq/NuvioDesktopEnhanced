# Desktop XMLTV guide parser

The Rust pilot scans a complete guide in one JNI call. It reads channels and programme fields, decodes entities and CDATA, parses timestamps, and filters programmes to the requested window. Kotlin handles guide downloads and decompression. Both parsers use the same Kotlin code for channel aliases, programme ordering, deduplication, and missing end times.

## Try the desktop pilot

Build the crate with `cargo build --release --locked`. Include this crate's `target/release` directory in the desktop JVM's `java.library.path`.

| JVM property | Behavior |
| --- | --- |
| `-Dnuvio.xmltv.guide.rust=shadow` | Compare both final schedules and display the Kotlin schedule. Log the first mismatch without guide content. |
| `-Dnuvio.xmltv.guide.rust=on` | Use the Rust schedule when available. Fall back to Kotlin if the library is missing or Rust declines the text. |
| Property unset | Use Kotlin. |

Text with unpaired UTF-16 surrogates can fall back to Kotlin. The pilot is available from a development build. The distribution workflow does not bundle this library.

## Verify the parser

`cases.jsonl` contains Kotlin's recorded scanner output. Run `rust-anything diff .` and `rust-anything gate .` here, with the JDK and Kotlin compiler available and Nuvio's Live TV model classes and Kotlin entity decoder on the classpath. The input fixtures are in `benchmark/inputs.jsonl`.

`benchmark/XmltvGuideBenchmark.kt` exercises the desktop parser's actual JNI and schedule assembly. Its `verify` mode accepts the fixture path. Its `benchmark` mode accepts channel and programme-slot counts and measures time from the XML string to the finished schedule.

Compare full refresh time and peak CPU and memory on the same real guide. Spot-check programme times, channel aliases, and titles with special characters. Use shadow mode to verify schedules and run the two parsers separately to measure performance.

## Windows pilot measurements

Each entry is the median of three separate JVM runs. Timing includes returning the final schedule from the XML string, including JNI and Kotlin model assembly. Peak memory is the process working-set high-water mark.

| Synthetic input | Kotlin parse | Rust parse | Kotlin peak memory | Rust peak memory |
| --- | ---: | ---: | ---: | ---: |
| 5,000 programmes | 15.2 ms | 9.1 ms | 117 MiB | 95 MiB |
| 150,000 programmes | 136 ms | 163 ms | 233 MiB | 215 MiB |

Download, decompression, and UI rendering were outside this benchmark. Kotlin remains the default while the Rust pilot is tested on real guides.

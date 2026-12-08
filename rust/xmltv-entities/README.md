# XMLTV entity decoder

Nuvio Desktop can decode XMLTV entities with Rust through JNI. The Kotlin decoder remains the default on every platform. The Rust code receives UTF-16 code units so it can preserve the original treatment of malformed entities, supplementary characters, and isolated surrogates.

## Run the desktop pilot

Build the native library from this directory with `cargo build --release --locked`. Point the desktop JVM’s `java.library.path` to this crate’s `target/release` directory and set `nuvio.xmltv.rust` to a pilot mode.

| JVM property | Behavior |
| --- | --- |
| `-Dnuvio.xmltv.rust=shadow` | Compare both decoders and display the Kotlin result. The first difference is logged without guide text. |
| `-Dnuvio.xmltv.rust=on` | Use the Rust result when available and fall back to Kotlin if the library or entry point is unavailable. |
| Property unset | Use Kotlin. |

The existing release installers omit this pilot library. Test from a desktop development build.

## Verification

From this directory, with Rust, a JDK, and Kotlin on PATH:

```sh
rust-anything record . --count 80 --inputs benchmark/inputs.jsonl
rust-anything build .
rust-anything diff .
rust-anything gate .
```

`benchmark/XmltvBenchmark.kt` exercises the same JNI method as the application and the platform decoder entry point. Compile it with the common XMLTV decoder and platform declaration, and the desktop implementation and JNI loader. Run it with the Java properties above and pass `benchmark` to measure median time per string. It also checks parity across every UTF-16 code unit in numeric entities and on seeded guide-like text.

## What to monitor

Compare refresh time, peak CPU, and peak memory on the same guide file. Check titles and descriptions with literal ampersands, mixed languages, and emoji. Use shadow mode to check for differences on real guides before enabling Rust on a test machine. The synthetic benchmark measures decoding time, which is only one part of a guide refresh.

#![deny(unsafe_code)]

use jni::{
    JNIEnv,
    objects::{JByteArray, JClass},
    sys::jbyteArray,
};
use srt_cues::port::{append_native_cue, normalize_text, parse_time, trim};
use std::borrow::Cow;

fn is_metadata(line: &str) -> bool {
    matches!(line, "STYLE" | "REGION" | "NOTE")
        || line.starts_with("NOTE ")
        || line.starts_with("NOTE\t")
}

fn timing(line: &str) -> Option<(i64, i64)> {
    let (start, end) = line.split_once("-->")?;
    if end.contains("-->") {
        return None;
    }
    let start = parse_time(start)?;
    let end = parse_time(end)?;
    (end.wrapping_sub(start) > 0).then_some((start, end))
}

fn parse(text: &str, mut emit: impl FnMut(i64, i64, &str) -> Option<()>) -> Option<()> {
    let normalized;
    let text = if text.contains('\r') {
        normalized = text.replace("\r\n", "\n").replace('\r', "\n");
        &normalized
    } else {
        text
    };

    let mut lines = text.split('\n').map(trim).peekable();

    while let Some(line) = lines.next() {
        if line.is_empty() || line.starts_with("WEBVTT") {
            continue;
        }

        let next = lines.peek().copied().unwrap_or("");
        if is_metadata(line) && !next.contains("-->") {
            for metadata_line in lines.by_ref() {
                if metadata_line.is_empty() {
                    break;
                }
            }
            continue;
        }

        let has_id = !line.contains("-->");
        let Some((start, end)) = timing(if has_id { next } else { line }) else {
            continue;
        };
        if has_id {
            lines.next();
        }

        let mut body = Cow::Borrowed("");
        for body_line in lines.by_ref() {
            if body_line.is_empty() {
                break;
            }
            if body.is_empty() {
                body = Cow::Borrowed(body_line);
            } else {
                body.to_mut().push('\n');
                body.to_mut().push_str(body_line);
            }
        }
        if body.contains(['<', '&', '\t']) || body.contains("  ") {
            body = Cow::Owned(normalize_text(&body));
        }
        if !body.is_empty() {
            emit(start, end, &body)?;
        }
    }
    Some(())
}

pub fn vtt_rows_for_parity(text: String) -> Result<Vec<String>, String> {
    let mut rows = Vec::new();
    parse(&text, |start, end, body| {
        rows.extend([start.to_string(), end.to_string(), body.to_owned()]);
        Some(())
    });
    Ok(rows)
}

#[expect(
    unsafe_code,
    reason = "The JVM resolves this exact native method symbol"
)]
// SAFETY: This is the unique JNI name and matches the JVM static native declaration.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_player_DesktopVttParser_parseNative<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bytes: JByteArray<'local>,
) -> jbyteArray {
    std::panic::catch_unwind(|| {
        let bytes = env.convert_byte_array(bytes).ok()?;
        let input = std::str::from_utf8(&bytes).ok()?;
        let mut result = Vec::new();
        parse(input, |start, end, body| {
            append_native_cue(&mut result, start, end, body)
        })?;
        env.byte_array_from_slice(&result)
            .ok()
            .map(JByteArray::into_raw)
    })
    .ok()
    .flatten()
    .unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_cues_after_metadata_and_cue_ids() {
        let text = "WEBVTT\n\nNOTE something\nignored\n\nid\n00:01.5 --> 00:03 line:90%\n<v Speaker>Hello 😀";
        let rows = vtt_rows_for_parity(text.into()).unwrap();
        assert_eq!(rows, ["1500", "3000", "Hello 😀"]);
    }

    #[test]
    fn rejects_bad_ranges_and_keeps_cue_order() {
        let text = "WEBVTT\r\n\r\n00:04 --> 00:01\r\nbad\r\n\r\n00:08 --> 00:09\r\nlater\r\n\r\n00:02 --> 00:03\r\nearlier";
        let rows = vtt_rows_for_parity(text.into()).unwrap();
        assert_eq!(rows, ["8000", "9000", "later", "2000", "3000", "earlier"]);
    }
}

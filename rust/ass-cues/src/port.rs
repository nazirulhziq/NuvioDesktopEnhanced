#![deny(unsafe_code)]

use jni::{
    JNIEnv,
    objects::{JByteArray, JClass},
    sys::jbyteArray,
};
use regex::Regex;
use srt_cues::port::{append_native_cue, normalize_text, parse_timestamp, trim};
use std::sync::LazyLock;

static OVERRIDE_TAG: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\{[^}]*\}").unwrap());

struct Cue {
    start: i64,
    end: i64,
    text: String,
}

struct EventFormat {
    columns: usize,
    start: usize,
    end: usize,
    text: usize,
}

impl EventFormat {
    const DEFAULT: Self = Self {
        columns: 10,
        start: 1,
        end: 2,
        text: 9,
    };

    fn from_header(header: &str) -> Self {
        let mut result = Self::DEFAULT;
        let mut start = None;
        let mut end = None;
        let mut text = None;
        let mut columns = 0;
        for (index, field) in header.split(',').map(trim).enumerate() {
            columns += 1;
            if matches_keyword(field, "Start") {
                start.get_or_insert(index);
            } else if matches_keyword(field, "End") {
                end.get_or_insert(index);
            } else if matches_keyword(field, "Text") {
                text.get_or_insert(index);
            }
        }
        result.columns = columns;
        result.start = start.unwrap_or(result.start);
        result.end = end.unwrap_or(result.end);
        result.text = text.unwrap_or(result.text);
        result
    }

    fn parse(&self, payload: &str) -> Option<Cue> {
        let (mut start, mut end, mut body) = (None, None, None);
        for (index, value) in payload.splitn(self.columns, ',').map(trim).enumerate() {
            if index == self.start {
                start = parse_timestamp(value);
            }
            if index == self.end {
                end = parse_timestamp(value);
            }
            if index == self.text {
                body = Some(value);
            }
        }
        let start = start?;
        let end = end.unwrap_or_else(|| start.wrapping_add(3_000));
        if end.wrapping_sub(start) <= 0 {
            return None;
        }
        let stripped = OVERRIDE_TAG.replace_all(body?, "");
        let text = normalize_text(
            &stripped
                .replace("\\N", "\n")
                .replace("\\n", "\n")
                .replace("\\h", " "),
        );
        (!text.is_empty()).then_some(Cue { start, end, text })
    }
}

// Kotlin/JVM compares ASCII keywords using the Unicode upper-then-lower rule.
fn matches_keyword(value: &str, keyword: &str) -> bool {
    let mut input = value.chars();
    for ascii in keyword.chars() {
        let Some(ch) = input.next() else { return false };
        let ch = match ch {
            '\u{0130}' | '\u{0131}' => 'i',
            '\u{017f}' => 's',
            '\u{212a}' => 'k',
            other => other,
        };
        if !ch.eq_ignore_ascii_case(&ascii) {
            return false;
        }
    }
    input.next().is_none()
}

fn parse(input: &str) -> Vec<Cue> {
    let mut events = false;
    let mut format = EventFormat::DEFAULT;
    let mut cues = Vec::new();
    for line in input.split(['\r', '\n']).map(trim) {
        if matches_keyword(line, "[Events]") {
            events = true;
        } else if line.starts_with('[') && line.ends_with(']') {
            events = false;
        } else if events && let Some((key, value)) = line.split_once(':') {
            if matches_keyword(key, "Format") {
                format = EventFormat::from_header(value);
            } else if matches_keyword(key, "Dialogue")
                && let Some(cue) = format.parse(value)
            {
                cues.push(cue);
            }
        }
    }
    cues.sort_by_key(|cue| cue.start);
    cues
}

pub fn ass_rows_for_parity(text: String) -> Result<Vec<String>, String> {
    Ok(parse(&text)
        .into_iter()
        .flat_map(|cue| [cue.start.to_string(), cue.end.to_string(), cue.text])
        .collect())
}

#[expect(
    unsafe_code,
    reason = "The JVM resolves this exact native method symbol"
)]
// SAFETY: This is the unique JNI name and matches the JVM static native declaration.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_player_DesktopAssParser_parseNative<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bytes: JByteArray<'local>,
) -> jbyteArray {
    std::panic::catch_unwind(|| {
        let bytes = env.convert_byte_array(bytes).ok()?;
        let input = std::str::from_utf8(&bytes).ok()?;
        let mut result = Vec::new();
        for cue in parse(input) {
            append_native_cue(&mut result, cue.start, cue.end, &cue.text)?;
        }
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
    fn uses_custom_format_and_keeps_commas_and_dialogue_escapes() {
        let input = "[Events]\nFormat: End, Start, Text\nDialogue: 0:03.25, 0:02.05, {\\an8}First, part\\NSecond\\hline";
        assert_eq!(
            ass_rows_for_parity(input.into()).unwrap(),
            ["2050", "3250", "First, part\nSecond line"]
        );
    }

    #[test]
    fn sorts_stably_and_uses_default_duration_for_invalid_end() {
        let input = "[Events]\nFormat: Start,End,Text\nDialogue: 0:03,bad,Later\nDialogue: 0:01,0:02,First\nDialogue: 0:01,0:03,Also first";
        assert_eq!(
            ass_rows_for_parity(input.into()).unwrap(),
            [
                "1000",
                "2000",
                "First",
                "1000",
                "3000",
                "Also first",
                "3000",
                "6000",
                "Later"
            ]
        );
    }
}

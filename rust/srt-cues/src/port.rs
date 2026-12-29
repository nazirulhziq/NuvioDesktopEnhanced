#![deny(unsafe_code)]

use jni::{
    JNIEnv,
    objects::{JByteArray, JClass},
    sys::jbyteArray,
};
use regex::Regex;
use std::sync::LazyLock;

static BLOCKS: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\n[ \t\n\x0B\x0C\r]*\n").unwrap());
static LINES: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\r\n|\r|\n").unwrap());
static INDEX: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\A\p{Nd}+\z").unwrap());
struct Cue {
    start: i64,
    end: i64,
    text: String,
}

fn kotlin_space(ch: char) -> bool {
    matches!(ch, '\u{9}'..='\u{D}' | '\u{1C}'..=' ' | '\u{A0}' | '\u{1680}'
        | '\u{2000}'..='\u{200A}' | '\u{2028}' | '\u{2029}' | '\u{202F}' | '\u{205F}' | '\u{3000}')
}

pub fn trim(value: &str) -> &str {
    value.trim_matches(kotlin_space)
}

pub fn parse_time(value: &str) -> Option<i64> {
    parse_timestamp(trim(value).split(' ').next()?)
}

pub fn parse_timestamp(value: &str) -> Option<i64> {
    let mut fields = trim(value).split(':');
    let first = fields.next()?;
    let second = fields.next()?;
    let (hours, minutes, seconds) = if let Some(third) = fields.next() {
        if fields.next().is_some() || first.is_empty() || !first.bytes().all(|b| b.is_ascii_digit())
        {
            return None;
        }
        (first.parse::<i64>().unwrap_or(0), second, third)
    } else {
        (0, first, second)
    };
    if !(1..=2).contains(&minutes.len()) || !minutes.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let [tens, ones, tail @ ..] = seconds.as_bytes() else {
        return None;
    };
    if !tens.is_ascii_digit() || !ones.is_ascii_digit() {
        return None;
    }
    let millis = match tail {
        [] => 0,
        [b'.' | b',', fraction @ ..]
            if !fraction.is_empty() && fraction.iter().all(u8::is_ascii_digit) =>
        {
            let mut millis = 0;
            for (index, &digit) in fraction.iter().take(3).enumerate() {
                millis += i64::from(digit - b'0') * [100, 10, 1][index];
            }
            millis
        }
        _ => return None,
    };
    let minutes = minutes.parse::<i64>().ok()?;
    let seconds = i64::from(*tens - b'0') * 10 + i64::from(*ones - b'0');
    Some(
        hours
            .wrapping_mul(3600)
            .wrapping_add(minutes * 60 + seconds)
            .wrapping_mul(1000)
            .wrapping_add(millis),
    )
}

pub fn normalize_text(text: &str) -> String {
    autosync_cue_text::port::normalize_subtitle_text(text)
}

fn parse(text: &str) -> impl Iterator<Item = Cue> + '_ {
    BLOCKS.split(text).filter_map(|block| {
        let mut lines = LINES.split(block).map(trim).filter(|line| !line.is_empty());
        let first = lines.next()?;
        let numeric_index = if first.is_ascii() {
            first.bytes().all(|byte| byte.is_ascii_digit())
        } else {
            INDEX.is_match(first) && first.chars().all(|ch| ch.len_utf16() == 1)
        };
        let timing = if numeric_index { lines.next()? } else { first };
        let mut times = timing.split("-->");
        let start = parse_time(times.next()?)?;
        let end = parse_time(times.next()?)?;
        if times.next().is_some() || end.wrapping_sub(start) <= 0 {
            return None;
        }
        let mut body = String::new();
        for line in lines {
            if !body.is_empty() {
                body.push('\n');
            }
            body.push_str(line);
        }
        let text = normalize_text(&body);
        (!text.is_empty()).then_some(Cue { start, end, text })
    })
}

pub fn append_native_cue(output: &mut Vec<u8>, start: i64, end: i64, text: &str) -> Option<()> {
    let length = i32::try_from(text.len()).ok()?;
    output.extend(start.to_be_bytes());
    output.extend(end.to_be_bytes());
    output.extend(length.to_be_bytes());
    output.extend(text.as_bytes());
    Some(())
}

pub fn srt_rows_for_parity(text: String) -> Result<Vec<String>, String> {
    Ok(parse(&text)
        .flat_map(|cue| [cue.start.to_string(), cue.end.to_string(), cue.text])
        .collect())
}

#[expect(
    unsafe_code,
    reason = "The JVM resolves this exact native method symbol"
)]
// SAFETY: This is the unique JNI name and matches the JVM static native declaration.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_player_DesktopSrtParser_parseNative<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bytes: JByteArray<'local>,
) -> jbyteArray {
    std::panic::catch_unwind(|| {
        let data = env.convert_byte_array(bytes).ok()?;
        let input = std::str::from_utf8(&data).ok()?;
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
    fn preserves_order_and_strips_html_tags() {
        let rows = srt_rows_for_parity(
            "1\n00:04 --> 00:05\n<i>A</i>\n \n2\n00:01.5 --> 00:02\nB 😀".into(),
        )
        .unwrap();
        assert_eq!(rows, ["4000", "5000", "A", "1500", "2000", "B 😀"]);
    }

    #[test]
    fn drops_invalid_timing_and_empty_cues() {
        let rows =
            srt_rows_for_parity("00:04 --> 00:01\nBackwards\n\n00:01 --> 00:02\n<i></i>".into())
                .unwrap();
        assert!(rows.is_empty());
    }
}

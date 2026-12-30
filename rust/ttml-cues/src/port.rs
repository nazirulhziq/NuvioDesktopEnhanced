#![deny(unsafe_code)]

use jni::{
    JNIEnv,
    objects::{JByteArray, JClass},
    sys::jbyteArray,
};
use regex::Regex;
use srt_cues::port::{append_native_cue, normalize_text, parse_timestamp, trim};
use std::sync::LazyLock;

pub static PARAGRAPH: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?s)<[pP](?-u:\b)([^>]*)>(.*?)</[pP]>").unwrap());
pub static BEGIN: LazyLock<Regex> = LazyLock::new(|| attribute_pattern("[bB][eE][gG][iI][nN]"));
pub static START: LazyLock<Regex> = LazyLock::new(|| attribute_pattern("[sS][tT][aA][rR][tT]"));
pub static END: LazyLock<Regex> = LazyLock::new(|| attribute_pattern("[eE][nN][dD]"));
pub static LINE_BREAK: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"<[bB][rR][ \t\n\x0B\x0C\r]*/?>").unwrap());
pub static OFFSET: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"\A([0-9]+(?:\.[0-9]+)?)([mM][sS]|[hHmMsS])\z").unwrap());
static DECIMAL: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\A\p{Nd}\z").unwrap());

struct Cue {
    start: i64,
    end: i64,
    text: String,
}

pub fn attribute_pattern(name: &str) -> Regex {
    Regex::new(&format!(
        r#"(?-u:\b){name}[ \t\n\x0B\x0C\r]*=[ \t\n\x0B\x0C\r]*["']([^"']+)["']"#
    ))
    .unwrap()
}

pub fn attribute<'a>(pattern: &Regex, attrs: &'a str) -> Option<&'a str> {
    let value = pattern.captures(attrs)?.get(1)?.as_str();
    (!trim(value).is_empty()).then_some(value)
}

fn decimal_in_bmp(ch: char) -> Option<char> {
    fn is_decimal(ch: char) -> bool {
        DECIMAL.is_match(ch.encode_utf8(&mut [0; 4]))
    }
    if ch.len_utf16() != 1 || !is_decimal(ch) {
        return None;
    }
    // Decimal digit blocks have ten consecutive code points, beginning with zero.
    let code = u32::from(ch);
    let start = (0..code)
        .rev()
        .take_while(|&n| char::from_u32(n).is_some_and(is_decimal))
        .count();
    char::from_digit((start % 10) as u32, 10)
}

pub fn parse_jvm_long(value: &str) -> Option<i64> {
    if value.is_ascii() {
        return value.parse().ok();
    }
    let mut ascii = String::with_capacity(value.len());
    for (index, ch) in value.chars().enumerate() {
        ascii.push(if index == 0 && matches!(ch, '+' | '-') {
            ch
        } else {
            decimal_in_bmp(ch)?
        });
    }
    ascii.parse().ok()
}

fn frame_clock(value: &str) -> Option<i64> {
    let mut parts = value.split(':');
    let hours = parse_jvm_long(parts.next()?)?;
    let minutes = parse_jvm_long(parts.next()?)?;
    let seconds = parse_jvm_long(parts.next()?)?;
    let frames = parse_jvm_long(parts.next()?.split('.').next()?)?;
    if parts.next().is_some() {
        return None;
    }
    Some(
        hours
            .wrapping_mul(3_600_000)
            .wrapping_add(minutes.wrapping_mul(60_000))
            .wrapping_add(seconds.wrapping_mul(1_000))
            .wrapping_add(frames.wrapping_mul(1_000) / 30)
            .max(0),
    )
}

fn timestamp(value: &str) -> Option<i64> {
    let token = trim(value).split(' ').next()?;
    if token.is_empty() {
        return None;
    }
    if let Some(ms) = frame_clock(token).or_else(|| parse_timestamp(token)) {
        return Some(ms);
    }
    let groups = OFFSET.captures(token)?;
    let offset: f64 = groups[1].parse().ok()?;
    let unit = groups[2].as_bytes();
    let multiplier = match (unit[0].to_ascii_lowercase(), unit.len()) {
        (b'h', _) => 3_600_000.0,
        (b'm', 1) => 60_000.0,
        (b's', _) => 1_000.0,
        _ => 1.0,
    };
    Some(((offset * multiplier) as i64).max(0))
}

fn parse(input: &str) -> Vec<Cue> {
    let mut cues: Vec<_> = PARAGRAPH
        .captures_iter(input)
        .filter_map(|p| {
            let attrs = &p[1];
            let start = timestamp(attribute(&BEGIN, attrs).or_else(|| attribute(&START, attrs))?)?;
            let end = attribute(&END, attrs)
                .and_then(timestamp)
                .unwrap_or_else(|| start.wrapping_add(3_000));
            if end.wrapping_sub(start) <= 0 {
                return None;
            }
            let text = normalize_text(&LINE_BREAK.replace_all(&p[2], "\n"));
            (!text.is_empty()).then_some(Cue { start, end, text })
        })
        .collect();
    cues.sort_by_key(|cue| cue.start);
    cues
}

pub fn ttml_rows_for_parity(text: String) -> Result<Vec<String>, String> {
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
pub extern "system" fn Java_com_nuvio_app_features_player_DesktopTtmlParser_parseNative<'local>(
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
    fn handles_offset_units_and_line_breaks() {
        let input = r#"<tt><p begin="1.5s" end="2900ms">First<BR />second &amp; third</p></tt>"#;
        assert_eq!(
            ttml_rows_for_parity(input.into()).unwrap(),
            ["1500", "2900", "First\nsecond & third"]
        );
    }

    #[test]
    fn sorts_stably_and_handles_frame_time_and_default_end() {
        let input = "<p begin='2s'>Later</p><p begin='00:00:01:15' end='bad'>First</p><p start='1.5s' end='2s'>Also first</p>";
        assert_eq!(
            ttml_rows_for_parity(input.into()).unwrap(),
            [
                "1500",
                "4500",
                "First",
                "1500",
                "2000",
                "Also first",
                "2000",
                "5000",
                "Later"
            ]
        );
    }
}

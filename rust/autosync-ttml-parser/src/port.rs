use jni::{
    JNIEnv,
    objects::{JByteArray, JClass},
    sys::jbyteArray,
};
use regex::Regex;
use srt_cues::port::{append_native_cue, parse_timestamp, trim};
use std::borrow::Cow;
use std::sync::LazyLock;
use ttml_cues::port::{
    BEGIN, END, LINE_BREAK, OFFSET, PARAGRAPH, START, attribute, attribute_pattern, parse_jvm_long,
};

static ROOT: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"<[tT][tT](?-u:\b)([^>]*)>").expect("static TTML root pattern"));
static FRAME_RATE: LazyLock<Regex> =
    LazyLock::new(|| attribute_pattern("[fF][rR][aA][mM][eE][rR][aA][tT][eE]"));
static TTP_FRAME_RATE: LazyLock<Regex> =
    LazyLock::new(|| attribute_pattern("[tT][tT][pP]:[fF][rR][aA][mM][eE][rR][aA][tT][eE]"));
static MULTIPLIER: LazyLock<Regex> = LazyLock::new(|| {
    attribute_pattern(
        "[fF][rR][aA][mM][eE][rR][aA][tT][eE][mM][uU][lL][tT][iI][pP][lL][iI][eE][rR]",
    )
});
static TTP_MULTIPLIER: LazyLock<Regex> = LazyLock::new(|| {
    attribute_pattern(
        "[tT][tT][pP]:[fF][rR][aA][mM][eE][rR][aA][tT][eE][mM][uU][lL][tT][iI][pP][lL][iI][eE][rR]",
    )
});
static DECIMAL_FLOAT: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"\A[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?[dDfF]?\z")
        .expect("static Java decimal pattern")
});
static JAVA_HEX_FLOAT: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r"\A[+-]?0[xX](?:[0-9a-fA-F]+(?:\.[0-9a-fA-F]*)?|\.[0-9a-fA-F]+)[pP][+-]?[0-9]+[dDfF]?\z",
    )
    .expect("static Java hex float pattern")
});

struct Cue<'a> {
    start: i64,
    end: i64,
    raw_text: Cow<'a, str>,
}

#[derive(Default)]
struct Parser {
    needs_kotlin: bool,
}

impl Parser {
    fn double(&mut self, raw: &str) -> Option<f64> {
        let value = raw.trim_matches(|ch| ch <= ' ');
        match value {
            "NaN" | "+NaN" | "-NaN" => Some(f64::NAN),
            "Infinity" | "+Infinity" => Some(f64::INFINITY),
            "-Infinity" => Some(f64::NEG_INFINITY),
            _ if DECIMAL_FLOAT.is_match(value) => {
                value.trim_end_matches(['d', 'D', 'f', 'F']).parse().ok()
            }
            _ if JAVA_HEX_FLOAT.is_match(value) => {
                self.needs_kotlin = true;
                None
            }
            _ => None,
        }
    }

    fn frame_rate(&mut self, input: &str) -> f64 {
        let attrs = ROOT
            .captures(input)
            .and_then(|root| root.get(1))
            .map_or("", |m| m.as_str());
        let base = attribute(&TTP_FRAME_RATE, attrs)
            .and_then(|value| self.double(value))
            .or_else(|| attribute(&FRAME_RATE, attrs).and_then(|value| self.double(value)))
            .unwrap_or(30.0);
        let adjustment = attribute(&TTP_MULTIPLIER, attrs)
            .or_else(|| attribute(&MULTIPLIER, attrs))
            .and_then(|value| {
                let mut parts = trim(value)
                    .split([' ', '\t', '\n', '\u{b}', '\u{c}', '\r'])
                    .filter(|p| !p.is_empty());
                let numerator = self.double(parts.next()?)?;
                let denominator = self.double(parts.next()?)?;
                (parts.next().is_none() && denominator > 0.0).then_some(numerator / denominator)
            })
            .unwrap_or(1.0);
        let rate = base * adjustment;
        if rate.is_finite() && rate > 0.0 {
            rate
        } else {
            30.0
        }
    }

    fn frame_clock(&mut self, time: &str, rate: f64) -> Option<i64> {
        let mut parts = time.split(':');
        let hours = parse_jvm_long(parts.next()?)?;
        let minutes = parse_jvm_long(parts.next()?)?;
        let seconds = parse_jvm_long(parts.next()?)?;
        let frames = parts.next()?;
        if parts.next().is_some() {
            return None;
        }
        let frames = self.double(frames)? * 1_000.0 / rate;
        Some(
            ((hours as f64 * 3_600_000.0
                + minutes as f64 * 60_000.0
                + seconds as f64 * 1_000.0
                + frames) as i64)
                .max(0),
        )
    }

    fn timestamp(&mut self, raw: &str, rate: f64) -> Option<i64> {
        let time = trim(raw).split(' ').next()?;
        if let Some(ms) = self
            .frame_clock(time, rate)
            .or_else(|| parse_timestamp(time))
        {
            return Some(ms);
        }
        let groups = OFFSET.captures(time)?;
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

    fn parse<'a>(&mut self, input: &'a str) -> Vec<Cue<'a>> {
        let rate = self.frame_rate(input);
        let mut cues: Vec<_> = PARAGRAPH
            .captures_iter(input)
            .filter_map(|row| {
                let attrs = row.get(1)?.as_str();
                let start = self.timestamp(
                    attribute(&BEGIN, attrs).or_else(|| attribute(&START, attrs))?,
                    rate,
                )?;
                let end = attribute(&END, attrs)
                    .and_then(|time| self.timestamp(time, rate))
                    .unwrap_or_else(|| start.wrapping_add(3000));
                if end.wrapping_sub(start) <= 0 {
                    return None;
                }
                let raw_text = LINE_BREAK.replace_all(row.get(2)?.as_str(), "\n");
                Some(Cue {
                    start,
                    end,
                    raw_text,
                })
            })
            .collect();
        cues.sort_by_key(|cue| cue.start);
        cues
    }
}

pub fn auto_sync_ttml_for_parity(raw: String, ignored: String) -> Result<Vec<String>, String> {
    if !ignored.is_empty() {
        return Ok(Vec::new());
    }
    Ok(Parser::default()
        .parse(&raw)
        .into_iter()
        .flat_map(|cue| {
            [
                cue.start.to_string(),
                cue.end.to_string(),
                cue.raw_text.into_owned(),
            ]
        })
        .collect())
}

fn native<'local>(env: &JNIEnv<'local>, bytes: &JByteArray<'local>) -> Option<JByteArray<'local>> {
    if env.get_array_length(bytes).ok()? > 256 * 1024 {
        return None;
    }
    let bytes = env.convert_byte_array(bytes).ok()?;
    let mut parser = Parser::default();
    let input = std::str::from_utf8(&bytes).ok()?;
    if input.contains(['\u{0130}', '\u{0131}', '\u{017f}', '\u{212a}']) {
        return None;
    }
    let rows = parser.parse(input);
    if parser.needs_kotlin {
        return None;
    }
    let mut output = Vec::new();
    for cue in rows {
        if cue.raw_text.is_empty() {
            return None;
        }
        append_native_cue(&mut output, cue.start, cue.end, &cue.raw_text)?;
    }
    env.byte_array_from_slice(&output).ok()
}

// SAFETY: JNI resolves this export to DesktopAutoSyncTtml.parseNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopAutoSyncTtml_parseNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bytes: JByteArray<'local>,
) -> jbyteArray {
    native(&env, &bytes).map_or(std::ptr::null_mut(), JByteArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::{Parser, auto_sync_ttml_for_parity};

    #[test]
    fn applies_root_multiplier_and_keeps_raw_text() {
        let raw = r#"<tt ttp:frameRate="24" ttp:frameRateMultiplier="1 2"><p begin='00:00:01:3'>Cue<br /><i>text</i></p></tt>"#;
        assert_eq!(
            auto_sync_ttml_for_parity(raw.into(), String::new()).expect("parse"),
            ["1250", "4250", "Cue\n<i>text</i>"]
        );
    }

    #[test]
    fn identifies_frame_rates_that_need_the_jvm_parser() {
        let mut parser = Parser::default();
        parser.parse("<tt frameRate='0x1.8p4'><p begin='3s'>Cue</p></tt>");
        assert!(parser.needs_kotlin);
    }
}

use std::borrow::Cow;

use jni::{
    JNIEnv,
    objects::{JByteArray, JClass, JString},
    sys::jbyteArray,
};

type ScanResult<T> = Result<T, &'static str>;

enum Row<'a> {
    Channel {
        id: Cow<'a, str>,
        names: Vec<Cow<'a, str>>,
    },
    Programme {
        channel: Cow<'a, str>,
        start: i64,
        end: i64,
        title: Cow<'a, str>,
        description: Option<Cow<'a, str>>,
        category: Option<Cow<'a, str>>,
    },
}

fn whitespace(ch: char) -> bool {
    matches!(ch, '\u{9}'..='\u{D}' | '\u{1C}'..=' ' | '\u{A0}' | '\u{1680}' |
        '\u{2000}'..='\u{200A}' | '\u{2028}' | '\u{2029}' | '\u{202F}' |
        '\u{205F}' | '\u{3000}')
}

fn trim(value: &str) -> &str {
    value.trim_matches(whitespace)
}

fn attr<'a>(tag: &'a str, name: &str) -> Option<&'a str> {
    let mut from = 0;
    while let Some(found) = tag[from..].find(name) {
        let start = from + found;
        from = start + name.len();
        if !tag[..start].chars().next_back().is_some_and(whitespace) {
            continue;
        }
        let after_name = tag[from..].trim_start_matches(whitespace);
        let Some(after_equals) = after_name.strip_prefix('=') else {
            continue;
        };
        let after_equals = after_equals.trim_start_matches(whitespace);
        let offset = tag.len() - after_equals.len();
        if let Some(quote @ ('\'' | '"')) = after_equals.chars().next() {
            return after_equals[1..].split_once(quote).map(|(value, _)| value);
        }
        from = offset;
    }
    None
}

struct Element<'a> {
    tag: &'a str,
    body: Option<&'a str>,
}

fn elements<'a>(
    mut rest: &'a str,
    open: &'static str,
    close: &'static str,
) -> impl Iterator<Item = Element<'a>> {
    std::iter::from_fn(move || {
        loop {
            let start = rest.find(open)?;
            let after_open = &rest[start + open.len()..];
            if !after_open
                .chars()
                .next()
                .is_none_or(|ch| ch == '/' || ch == '>' || whitespace(ch))
            {
                rest = after_open;
                continue;
            }
            let tag_end = rest[start..].find('>')? + start;
            let tag = &rest[start..tag_end];
            rest = &rest[tag_end + 1..];
            if tag.ends_with('/') {
                return Some(Element { tag, body: None });
            }
            let body_end = rest.find(close)?;
            let body = &rest[..body_end];
            rest = &rest[body_end + close.len()..];
            return Some(Element {
                tag,
                body: Some(body),
            });
        }
    })
}

fn entities(value: &str) -> ScanResult<Cow<'_, str>> {
    if !value.contains('&') {
        return Ok(Cow::Borrowed(value));
    }
    let units = value.encode_utf16().collect::<Vec<_>>();
    let decoded = xmltv_entities::port::decode(&units);
    String::from_utf16(&decoded)
        .map(Cow::Owned)
        .map_err(|_| "Unpaired XML character reference")
}

fn text(mut body: &str) -> ScanResult<Cow<'_, str>> {
    if !body.contains("<![CDATA[") {
        return entities(body);
    }
    let mut result = String::with_capacity(body.len());
    while let Some((before, cdata)) = body.split_once("<![CDATA[") {
        result.push_str(&entities(before)?);
        if let Some((literal, after)) = cdata.split_once("]]>") {
            result.push_str(literal);
            body = after;
        } else {
            result.push_str(cdata);
            return Ok(Cow::Owned(result));
        }
    }
    result.push_str(&entities(body)?);
    Ok(Cow::Owned(result))
}

fn trimmed(value: Cow<'_, str>) -> Cow<'_, str> {
    match value {
        Cow::Borrowed(value) => Cow::Borrowed(trim(value)),
        Cow::Owned(value) => {
            let selected = trim(&value);
            if selected.len() == value.len() {
                Cow::Owned(value)
            } else {
                Cow::Owned(selected.to_owned())
            }
        }
    }
}

fn texts<'a>(
    body: &'a str,
    open: &'static str,
    close: &'static str,
) -> impl Iterator<Item = ScanResult<Cow<'a, str>>> {
    elements(body, open, close)
        .filter_map(|element| element.body)
        .map(|body| text(body).map(trimmed))
        .filter(|result| result.as_ref().map_or(true, |value| !value.is_empty()))
}

fn id<'a>(tag: &'a str, key: &str) -> ScanResult<Option<Cow<'a, str>>> {
    let Some(value) = attr(tag, key) else {
        return Ok(None);
    };
    let value = trimmed(entities(value)?);
    Ok((!value.is_empty()).then_some(value))
}

fn digit(ch: char) -> Option<i64> {
    if ch.is_ascii_digit() {
        return Some(i64::from(ch as u8 - b'0'));
    }
    let unit = u16::try_from(u32::from(ch)).ok()?;
    xmltv_entities::port::digit(unit, 10).map(i64::from)
}

fn timestamp(value: &str) -> Option<i64> {
    let value = trim(value);
    let mut digits = [0; 14];
    let mut count = 0;
    let mut length = 0;
    for ch in value.chars() {
        let Some(digit) = digit(ch) else { break };
        if let Some(place) = digits.get_mut(count) {
            *place = digit;
        }
        count += 1;
        length += ch.len_utf8();
    }
    if count < 12 {
        return None;
    }
    let pair = |i: usize| digits[i] * 10 + digits[i + 1];
    let year = pair(0) * 100 + pair(2);
    let (month, day, hour, minute) = (pair(4), pair(6), pair(8), pair(10));
    if !(1..=12).contains(&month) || !(1..=31).contains(&day) || hour > 23 || minute > 59 {
        return None;
    }
    let second = if count >= 14 { pair(12).min(59) } else { 0 };
    let rest = trim(&value[length..]);
    let mut offset = 0;
    if let Some((sign @ ('+' | '-'), tail)) = rest
        .chars()
        .next()
        .map(|sign| (sign, &rest[sign.len_utf8()..]))
        && rest.encode_utf16().count() >= 5
    {
        let mut parts = tail.chars().filter_map(digit).take(4);
        if let Some(first) = parts.next() {
            let hours = parts.next().map_or(first, |second| first * 10 + second);
            let minutes = parts.next().map_or(0, |first| {
                parts.next().map_or(first, |second| first * 10 + second)
            });
            offset = (hours * 60 + minutes) * if sign == '-' { -1 } else { 1 };
        }
    }
    let year = year - i64::from(month <= 2);
    let era = year.div_euclid(400);
    let year_of_era = year - era * 400;
    let day_of_year = (153 * (month + if month > 2 { -3 } else { 9 }) + 2) / 5 + day - 1;
    let day_of_era = year_of_era * 365 + year_of_era / 4 - year_of_era / 100 + day_of_year;
    let epoch_days = era * 146_097 + day_of_era - 719_468;
    Some((epoch_days * 86_400 + hour * 3_600 + (minute - offset) * 60 + second) * 1_000)
}

fn scan<'a>(xml: &'a str, first: i64, last: i64, mut emit: impl FnMut(Row<'a>)) -> ScanResult<()> {
    for element in elements(xml, "<channel", "</channel>") {
        let Some(id) = id(element.tag, "id")? else {
            continue;
        };
        let names = if let Some(body) = element.body {
            texts(body, "<display-name", "</display-name>").collect::<ScanResult<_>>()?
        } else {
            Vec::new()
        };
        emit(Row::Channel { id, names });
    }
    for element in elements(xml, "<programme", "</programme>") {
        let Some(body) = element.body else { continue };
        let Some(channel) = id(element.tag, "channel")? else {
            continue;
        };
        let Some(start) = attr(element.tag, "start").and_then(timestamp) else {
            continue;
        };
        let end = attr(element.tag, "stop").and_then(timestamp);
        if start > last || end.is_some_and(|end| end < first) {
            continue;
        }
        let Some(title) = texts(body, "<title", "</title>").next().transpose()? else {
            continue;
        };
        emit(Row::Programme {
            channel,
            start,
            end: end.unwrap_or(-1),
            title,
            description: texts(body, "<desc", "</desc>").next().transpose()?,
            category: texts(body, "<category", "</category>").next().transpose()?,
        });
    }
    Ok(())
}

pub fn xmltv_rows_for_parity(xml: String, start: i64, end: i64) -> Result<Vec<String>, String> {
    let mut output = Vec::new();
    scan(&xml, start, end, |row| match row {
        Row::Channel { id, names } => {
            output.extend(["channel".into(), id.into_owned(), names.len().to_string()]);
            output.extend(names.into_iter().map(Cow::into_owned));
        }
        Row::Programme {
            channel,
            start,
            end,
            title,
            description,
            category,
        } => output.extend([
            "programme".into(),
            channel.into_owned(),
            start.to_string(),
            end.to_string(),
            title.into_owned(),
            description.map_or_else(String::new, Cow::into_owned),
            category.map_or_else(String::new, Cow::into_owned),
        ]),
    })
    .map_err(str::to_owned)?;
    Ok(output)
}

fn encode(xml: &str, start: i64, end: i64) -> ScanResult<Vec<u8>> {
    fn count(output: &mut Vec<u8>, length: usize) {
        output.extend_from_slice(&(length as u32).to_be_bytes());
    }
    fn string(output: &mut Vec<u8>, value: &str) {
        count(output, value.len());
        output.extend_from_slice(value.as_bytes());
    }

    let mut output = Vec::new();
    scan(xml, start, end, |row| match row {
        Row::Channel { id, names } => {
            output.push(1);
            string(&mut output, &id);
            count(&mut output, names.len());
            for name in names {
                string(&mut output, &name);
            }
        }
        Row::Programme {
            channel,
            start,
            end,
            title,
            description,
            category,
        } => {
            output.push(2);
            string(&mut output, &channel);
            output.extend_from_slice(&start.to_be_bytes());
            output.extend_from_slice(&end.to_be_bytes());
            for value in [
                &title,
                description.as_deref().unwrap_or(""),
                category.as_deref().unwrap_or(""),
            ] {
                string(&mut output, value);
            }
        }
    })?;
    Ok(output)
}

// SAFETY: this symbol is reserved for DesktopXmltvGuideParser.parseNative's static JNI method.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_livetv_DesktopXmltvGuideParser_parseNative(
    mut env: JNIEnv<'_>,
    _class: JClass<'_>,
    xml: JString<'_>,
    start: i64,
    end: i64,
) -> jbyteArray {
    let result = (|| {
        let bytes = {
            let raw = env.get_string(&xml).ok()?;
            let decoded = cesu8::from_java_cesu8(raw.to_bytes()).ok()?;
            let bytes = encode(&decoded, start, end).ok()?;
            if bytes.len() > i32::MAX as usize {
                return None;
            }
            bytes
        };
        env.byte_array_from_slice(&bytes).ok()
    })();
    result.map_or(std::ptr::null_mut(), JByteArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_offsets_and_clamps_leap_seconds() {
        assert_eq!(timestamp("19700101080000 +08:00"), Some(0));
        assert_eq!(timestamp("١٩٦٩١٢٣١٢٣٥٩٦٠ Z"), Some(-1_000));
        assert_eq!(timestamp("19691231233000 -0030"), Some(0));
        assert_eq!(timestamp("19701301000000"), None);
    }

    #[test]
    fn extracts_text_around_cdata_and_preserves_unknown_entities() {
        let xml = "<channel id=' A&amp;B '><display-name/><display-name> A &amp; <![CDATA[<x>&gt;]]> </display-name></channel>";
        assert_eq!(
            xmltv_rows_for_parity(xml.into(), 0, 0).ok(),
            Some(vec![
                "channel".into(),
                "A&B".into(),
                "1".into(),
                "A & <x>&gt;".into()
            ])
        );
        assert!(encode("<channel id='&#xD800;'/>", 0, 0).is_err());
    }

    #[test]
    fn retains_programmes_at_window_boundaries_and_skips_missing_titles() {
        let xml = "<programme channel='a' start='19700101000000' stop='19700101000000'><title> </title><title>Link &unknown;</title></programme>";
        assert_eq!(
            xmltv_rows_for_parity(xml.into(), 0, 0).ok(),
            Some(vec![
                "programme".into(),
                "a".into(),
                "0".into(),
                "0".into(),
                "Link &unknown;".into(),
                "".into(),
                "".into()
            ])
        );
        assert_eq!(xmltv_rows_for_parity(xml.into(), 1, 10).ok(), Some(vec![]));
    }
}

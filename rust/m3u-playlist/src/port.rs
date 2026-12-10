use std::{borrow::Cow, collections::HashSet};

use jni::{
    JNIEnv,
    objects::{JByteArray, JClass},
    sys::jbyteArray,
};
use serde_json::Value;

type Headers = Vec<(String, String)>;
type ParseResult<T> = Result<T, &'static str>;

struct Info<'a> {
    name: &'a str,
    logo: &'a str,
    group: &'a str,
    epg: &'a str,
}

struct Channel<'a> {
    index: usize,
    info: Info<'a>,
    url: &'a str,
    stream_type: &'static str,
    headers: Headers,
}

fn whitespace(ch: char) -> bool {
    matches!(ch, '\u{9}'..='\u{D}' | '\u{1C}'..=' ' | '\u{A0}' | '\u{1680}' |
        '\u{2000}'..='\u{200A}' | '\u{2028}' | '\u{2029}' | '\u{202F}' |
        '\u{205F}' | '\u{3000}')
}

fn trim(value: &str) -> &str {
    value.trim_matches(whitespace)
}

fn starts(value: &str, prefix: &str) -> bool {
    value
        .as_bytes()
        .get(..prefix.len())
        .is_some_and(|head| head.eq_ignore_ascii_case(prefix.as_bytes()))
}

fn contains_ignore_case(value: &str, needle: &str) -> bool {
    value
        .as_bytes()
        .windows(needle.len())
        .any(|match_| match_.eq_ignore_ascii_case(needle.as_bytes()))
}

fn attr<'a>(line: &'a str, marker: &str) -> Option<&'a str> {
    let start = line
        .as_bytes()
        .windows(marker.len())
        .position(|candidate| candidate.eq_ignore_ascii_case(marker.as_bytes()))?
        + marker.len();
    Some(trim(line.get(start..)?.split_once('"')?.0))
}

fn first_attr<'a>(line: &'a str, markers: &[&str]) -> Option<&'a str> {
    markers.iter().find_map(|key| attr(line, key))
}

fn set_header(headers: &mut Headers, key: &str, value: &str) -> ParseResult<()> {
    let value = trim(value);
    let raw_key = trim(key);
    if value.is_empty() || raw_key.is_empty() || raw_key.contains(|ch| whitespace(ch) || ch == ':')
    {
        return Ok(());
    }
    if raw_key.contains(['İ', 'ı', 'ſ', 'K']) {
        return Err("Unicode header name");
    }
    let key = match raw_key.to_ascii_lowercase().as_str() {
        "user-agent" | "useragent" | "http-user-agent" => "User-Agent",
        "referer" | "referrer" | "http-referer" | "http-referrer" => "Referer",
        "origin" | "http-origin" => "Origin",
        "cookie" | "http-cookie" => "Cookie",
        _ => raw_key,
    };
    let mut previous = None;
    for (index, (old, _)) in headers.iter().enumerate() {
        if old.eq_ignore_ascii_case(key) {
            previous = Some(index);
            break;
        }
        // If an ASCII mismatch already rules out equality, the original's
        // JVM Unicode case table cannot affect this pair.
        if (!old.is_ascii() || !key.is_ascii()) && maybe_equal_on_jvm(old, key) {
            return Err("Unicode header name collision");
        }
    }
    if let Some(index) = previous {
        headers.remove(index);
    }
    headers.push((key.to_owned(), value.to_owned()));
    Ok(())
}

fn maybe_equal_on_jvm(a: &str, b: &str) -> bool {
    a.encode_utf16().count() == b.encode_utf16().count()
        && a.encode_utf16()
            .zip(b.encode_utf16())
            .all(|(x, y)| x >= 128 || y >= 128 || (x as u8).eq_ignore_ascii_case(&(y as u8)))
}

fn ext_info<'a>(line: &'a str, headers: &mut Headers) -> ParseResult<Info<'a>> {
    let mut quoted = false;
    let name = line
        .char_indices()
        .find_map(|(index, ch)| match ch {
            '"' => {
                quoted = !quoted;
                None
            }
            ',' if !quoted => Some(trim(&line[index + 1..])),
            _ => None,
        })
        .filter(|name| !name.is_empty())
        .or_else(|| attr(line, "tvg-name=\""))
        .unwrap_or("");

    for (key, markers) in [
        ("User-Agent", &["http-user-agent=\"", "user-agent=\""][..]),
        (
            "Referer",
            &[
                "http-referrer=\"",
                "http-referer=\"",
                "referrer=\"",
                "referer=\"",
            ][..],
        ),
    ] {
        if let Some(value) = first_attr(line, markers) {
            set_header(headers, key, value)?;
        }
    }
    Ok(Info {
        name,
        logo: attr(line, "tvg-logo=\"").unwrap_or(""),
        group: attr(line, "group-title=\"").unwrap_or(""),
        epg: attr(line, "tvg-id=\"").unwrap_or(""),
    })
}

fn decode_component(value: &str) -> ParseResult<Cow<'_, str>> {
    if !value.contains('%') {
        return Ok(Cow::Borrowed(value));
    }
    let mut bytes = value.bytes();
    let mut decoded = Vec::with_capacity(value.len());
    while let Some(ch) = bytes.next() {
        if ch == b'%' {
            let high = bytes.next().and_then(|byte| char::from(byte).to_digit(16));
            let low = bytes.next().and_then(|byte| char::from(byte).to_digit(16));
            let (Some(high), Some(low)) = (high, low) else {
                return Err("Invalid percent encoding");
            };
            decoded.push((16 * high + low) as u8);
        } else {
            decoded.push(ch);
        }
    }
    String::from_utf8(decoded)
        .map(Cow::Owned)
        .map_err(|_| "Invalid UTF-8 in header")
}

fn add_query(query: &str, headers: &mut Headers) -> ParseResult<()> {
    let mut pairs = Vec::new();
    for (key, value) in query.split('&').filter_map(|pair| pair.split_once('=')) {
        let key = decode_component(trim(key))?;
        let value = decode_component(trim(value).trim_matches('"'))?;
        if trim(&key).is_empty() || trim(&value).is_empty() {
            continue;
        }
        if let Some((_, old)) = pairs.iter_mut().find(|(existing, _)| *existing == key) {
            *old = value;
        } else {
            pairs.push((key, value));
        }
    }
    for (key, value) in pairs {
        set_header(headers, &key, &value)?;
    }
    Ok(())
}

fn add_http(value: &str, headers: &mut Headers) -> ParseResult<()> {
    let parsed = serde_json::from_str::<Value>(trim(value)).map_err(|_| "Lenient EXTHTTP JSON")?;
    if let Value::Object(pairs) = parsed {
        for (key, value) in pairs {
            match value {
                Value::String(value) => set_header(headers, &key, &value)?,
                Value::Bool(value) => {
                    set_header(headers, &key, if value { "true" } else { "false" })?
                }
                Value::Number(_) => return Err("Numeric EXTHTTP value"),
                _ => (),
            }
        }
    }
    Ok(())
}

fn add_kodi(key: &str, value: &str, headers: &mut Headers) -> ParseResult<Option<&'static str>> {
    let stream_type = match key {
        "inputstream.adaptive.manifest_type" => match value.to_ascii_lowercase().as_str() {
            "mpd" | "dash" => Some("dash"),
            "hls" | "m3u8" => Some("hls"),
            "ism" | "isml" | "smoothstreaming" => Some("ss"),
            _ => None,
        },
        "mimetype" if contains_ignore_case(value, "mpegurl") => Some("hls"),
        "mimetype" if contains_ignore_case(value, "dash") => Some("dash"),
        "inputstream.adaptive.stream_headers"
        | "inputstream.adaptive.common_headers"
        | "inputstream.adaptive.manifest_headers" => {
            add_query(value, headers)?;
            None
        }
        _ => None,
    };
    Ok(stream_type)
}

fn parse<'a>(payload: &'a str, mut emit: impl FnMut(Channel<'a>)) -> ParseResult<()> {
    let mut info = None;
    let mut headers = Vec::new();
    let mut stream_type = "";
    let mut seen = HashSet::new();
    let mut index = 0;
    for line in payload
        .split(['\r', '\n'])
        .map(trim)
        .filter(|line| !line.is_empty())
    {
        if line.starts_with('#') {
            // These characters can compare equal to ASCII under Kotlin's case folding.
            if line.contains(['İ', 'ı', 'ſ', 'K']) {
                return Err("Unicode directive case folding");
            }
            let directive = line.split_once(':').map_or("", |(_, rest)| rest);
            let (key, value) = directive
                .split_once('=')
                .map_or(("", ""), |(key, value)| (trim(key), trim(value)));
            if starts(line, "#EXTINF") {
                info = Some(ext_info(line, &mut headers)?);
            } else if starts(line, "#EXTVLCOPT") {
                let header = match key.to_ascii_lowercase().as_str() {
                    "http-user-agent" => Some("User-Agent"),
                    "http-referrer" | "http-referer" => Some("Referer"),
                    "http-origin" => Some("Origin"),
                    "http-cookie" => Some("Cookie"),
                    _ => None,
                };
                if let Some(header) = header {
                    set_header(&mut headers, header, value.trim_matches('"'))?;
                }
            } else if starts(line, "#EXTHTTP") {
                add_http(directive, &mut headers)?;
            } else if starts(line, "#KODIPROP")
                && !value.is_empty()
                && let Some(kind) = add_kodi(&key.to_ascii_lowercase(), value, &mut headers)?
            {
                stream_type = kind;
            }
            continue;
        }

        let (url, query) = line
            .split_once('|')
            .map_or((line, ""), |(url, query)| (trim(url), query));
        if url.is_empty() {
            continue;
        }
        add_query(query, &mut headers)?;
        let mut info = info.take().unwrap_or(Info {
            name: "",
            logo: "",
            group: "",
            epg: "",
        });
        if info.name.is_empty() {
            let last = url.rsplit('/').next().unwrap_or("");
            let name = last.split('?').next().unwrap_or("");
            info.name = if trim(name).is_empty() {
                "Channel"
            } else {
                name
            };
        }
        let headers = std::mem::take(&mut headers);
        let stream_type = std::mem::take(&mut stream_type);
        if seen.insert(url) {
            emit(Channel {
                index,
                info,
                url,
                stream_type,
                headers,
            });
        }
        index += 1;
    }
    Ok(())
}

fn channel_id(url: &str, index: usize) -> String {
    let hash = url.encode_utf16().fold(0u32, |hash, unit| {
        hash.wrapping_mul(31).wrapping_add(u32::from(unit))
    });
    format!("live:{hash:x}:{index}")
}

pub fn m3u_rows_for_parity(payload: String) -> Result<Vec<String>, String> {
    let mut rows = Vec::new();
    parse(&payload, |channel| {
        rows.push(channel_id(channel.url, channel.index));
        for value in [
            channel.info.name,
            channel.url,
            channel.info.logo,
            channel.info.group,
            channel.info.epg,
            channel.stream_type,
        ] {
            rows.push(value.to_owned());
        }
        let mut headers = channel.headers;
        if starts(channel.url, "http://") || starts(channel.url, "https://") {
            if let Some(index) = headers.iter().position(|(key, _)| key == "User-Agent") {
                let header = headers.remove(index);
                headers.insert(0, header);
            } else {
                headers.insert(
                    0,
                    ("User-Agent".to_owned(), "VLC/3.0.0 LibVLC/3.0.0".to_owned()), // recorded-literal: from LiveTvStreamHeaders.kt
                );
            }
        }
        rows.push(headers.len().to_string());
        for (key, value) in headers {
            rows.push(key);
            rows.push(value);
        }
    })
    .map_err(str::to_owned)?;
    Ok(rows)
}

fn encode(payload: &str) -> ParseResult<Vec<u8>> {
    fn write_count(output: &mut Vec<u8>, count: usize) {
        output.extend_from_slice(&(count as u32).to_be_bytes());
    }
    fn write(output: &mut Vec<u8>, value: &str) {
        write_count(output, value.len());
        output.extend_from_slice(value.as_bytes());
    }

    let mut output = Vec::new();
    parse(payload, |channel| {
        write_count(&mut output, channel.index);
        for value in [
            channel.info.name,
            channel.url,
            channel.info.logo,
            channel.info.group,
            channel.info.epg,
            channel.stream_type,
        ] {
            write(&mut output, value);
        }
        write_count(&mut output, channel.headers.len());
        for (key, value) in channel.headers {
            write(&mut output, &key);
            write(&mut output, &value);
        }
    })?;
    Ok(output)
}

// SAFETY: this symbol is reserved for DesktopM3uParser.parseNative's static JNI method.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_livetv_DesktopM3uParser_parseNative<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'_>,
    payload: JByteArray<'_>,
) -> jbyteArray {
    let parse_native = || {
        let bytes = env.convert_byte_array(payload).ok()?;
        let text = std::str::from_utf8(&bytes).ok()?;
        let encoded = encode(text).ok()?;
        env.byte_array_from_slice(&encoded).ok()
    };
    parse_native().map_or(std::ptr::null_mut(), JByteArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn retains_first_url_and_original_index() {
        let mut result = Vec::new();
        assert!(
            parse("https://x/a\r\nhttps://x/a\rhttps://x/b", |channel| result
                .push((channel.index, channel.info.name)))
            .is_ok()
        );
        assert_eq!(result, [(0, "a"), (2, "b")]);
    }

    #[test]
    fn preserves_header_precedence_and_kodi_type() {
        let mut result = Vec::new();
        assert!(parse("#EXTINF:-1 group-title=\"A,B\",News\n#EXTVLCOPT:http-origin=first\n#KODIPROP:inputstream.adaptive.manifest_type=MPD\nhttps://x/news|origin=last&X-Name=Caf%C3%A9", |channel| result.push((channel.info.group, channel.stream_type, channel.headers))).is_ok());
        assert_eq!(
            result,
            [(
                "A,B",
                "dash",
                vec![
                    ("Origin".into(), "last".into()),
                    ("X-Name".into(), "Café".into())
                ]
            )]
        );
    }

    #[test]
    fn declines_input_the_desktop_should_parse_in_kotlin() {
        assert!(encode("#EXTHTTP:{Referer:test}\nhttps://x/a").is_err());
        assert!(encode("https://x/a|Referer=%ZZ").is_err());
    }
}

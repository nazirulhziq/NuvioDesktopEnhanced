use jni::{
    JNIEnv,
    objects::{JByteArray, JClass},
    sys::jbyteArray,
};
use srt_cues::port::{parse_timestamp, trim};

#[derive(Default)]
struct Rows<'a> {
    styles: Vec<Style<'a>>,
    events: Vec<Event<'a>>,
}

struct Style<'a> {
    name: &'a str,
    alignment: Option<i32>,
    unsupported_alignment: bool,
}

struct Event<'a> {
    start: i64,
    end: i64,
    style: &'a str,
    name: &'a str,
    effect: &'a str,
    text: &'a str,
}

fn keyword(value: &str, expected: &str) -> bool {
    value
        .chars()
        .map(|letter| match letter {
            '\u{0130}' | '\u{0131}' => 'i',
            '\u{017f}' => 's',
            '\u{212a}' => 'k',
            letter => letter.to_ascii_lowercase(),
        })
        .eq(expected.chars())
}

fn index(fields: &[&str], name: &str, default: usize) -> usize {
    fields
        .iter()
        .position(|field| keyword(field, name))
        .unwrap_or(default)
}

fn style<'a>(payload: &'a str, fields: &[&str], legacy: bool) -> Option<Style<'a>> {
    let name_index = index(fields, "name", 0);
    let alignment_index = index(fields, "alignment", usize::MAX);
    let mut name = "";
    let mut alignment = None;
    let mut unsupported_alignment = false;
    for (index, field) in payload.split(',').enumerate() {
        if index == name_index {
            name = trim(field);
        }
        if index == alignment_index {
            unsupported_alignment = !trim(field).is_ascii();
            alignment = trim(field)
                .parse::<i32>()
                .ok()
                .map(|value| match (legacy, value) {
                    (true, 5..=7) => value + 2,
                    (true, 9..=11) => value - 5,
                    _ => value,
                });
        }
    }
    (!name.is_empty()).then_some(Style {
        name,
        alignment,
        unsupported_alignment,
    })
}

fn event<'a>(payload: &'a str, fields: &[&str]) -> Option<Event<'a>> {
    let columns = if fields.is_empty() { 10 } else { fields.len() };
    let parts: Vec<_> = payload.splitn(columns, ',').map(trim).collect();
    let start = parse_timestamp(parts.get(index(fields, "start", 1))?)?;
    let end = parts
        .get(index(fields, "end", 2))
        .and_then(|value| parse_timestamp(value))
        .unwrap_or_else(|| start.wrapping_add(3000));
    if end.wrapping_sub(start) <= 0 {
        return None;
    }
    let get = |name, default| {
        parts
            .get(index(fields, name, default))
            .copied()
            .unwrap_or("")
    };
    Some(Event {
        start,
        end,
        style: get("style", 3),
        name: get("name", 4),
        effect: get("effect", 8),
        text: parts.get(index(fields, "text", 9))?,
    })
}

fn scan(input: &str) -> Rows<'_> {
    let mut output = Rows::default();
    let mut section = String::new();
    let mut format = Vec::new();
    let mut style_format = Vec::new();
    for line in input.split(['\r', '\n']).map(trim) {
        if line.starts_with('[') && line.ends_with(']') {
            section = line.to_lowercase();
        } else if let Some((label, payload)) = line.split_once(':') {
            if section == "[events]" {
                if keyword(label, "format") {
                    format = payload.split(',').map(trim).collect();
                } else if keyword(label, "dialogue") {
                    output.events.extend(event(payload, &format));
                }
            } else if section.contains("styles") {
                if keyword(label, "format") {
                    style_format = payload.split(',').map(trim).collect();
                } else if keyword(label, "style") {
                    output
                        .styles
                        .extend(style(payload, &style_format, section == "[v4 styles]"));
                }
            }
        }
    }
    output
}

pub fn auto_sync_ass_scan_for_parity(raw: String, ignored: String) -> Result<Vec<String>, String> {
    if !ignored.is_empty() {
        return Ok(Vec::new());
    }
    let rows = scan(&raw);
    let mut output = Vec::new();
    for value in rows.styles {
        output.extend([
            "style".into(),
            value.name.into(),
            value
                .alignment
                .map(|value| value.to_string())
                .unwrap_or_default(),
        ]);
    }
    for value in rows.events {
        output.extend([
            "event".into(),
            value.start.to_string(),
            value.end.to_string(),
            value.style.into(),
            value.name.into(),
            value.effect.into(),
            value.text.into(),
        ]);
    }
    Ok(output)
}

fn append_text(buffer: &mut Vec<u8>, value: &str) {
    buffer.extend_from_slice(&(value.len() as u32).to_le_bytes());
    buffer.extend_from_slice(value.as_bytes());
}

fn native<'local>(env: &JNIEnv<'local>, bytes: &JByteArray<'local>) -> Option<JByteArray<'local>> {
    if env.get_array_length(bytes).ok()? > 256 * 1024 {
        return None;
    }
    let bytes = env.convert_byte_array(bytes).ok()?;
    let rows = scan(std::str::from_utf8(&bytes).ok()?);
    if rows.styles.iter().any(|style| style.unsupported_alignment) {
        return None;
    }
    let mut buffer = Vec::new();
    buffer.extend_from_slice(&(rows.styles.len() as u32).to_le_bytes());
    buffer.extend_from_slice(&(rows.events.len() as u32).to_le_bytes());
    for value in rows.styles {
        append_text(&mut buffer, value.name);
        buffer.extend_from_slice(&value.alignment.map_or(i64::MIN, i64::from).to_le_bytes());
    }
    for value in rows.events {
        buffer.extend_from_slice(&value.start.to_le_bytes());
        buffer.extend_from_slice(&value.end.to_le_bytes());
        for text in [value.style, value.name, value.effect, value.text] {
            append_text(&mut buffer, text);
        }
    }
    env.byte_array_from_slice(&buffer).ok()
}

// SAFETY: JNI resolves this export to DesktopAutoSyncAssScan.scanNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopAutoSyncAssScan_scanNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    input: JByteArray<'local>,
) -> jbyteArray {
    native(&env, &input).map_or(std::ptr::null_mut(), JByteArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::scan;

    #[test]
    fn retains_raw_styles_effects_and_dialogue_delimiters() {
        let result = scan(
            "[v4 styles]\nFormat: Alignment,Name\nStyle: 6, Sign\n[Events]\nDialogue: 0,0:01:02.5,oops,Sign,Name,0,0,0,Effect,one,two",
        );
        assert_eq!(result.styles[0].alignment, Some(8));
        assert_eq!(result.events[0].start, 62_500);
        assert_eq!(result.events[0].end, 65_500);
        assert_eq!(result.events[0].effect, "Effect");
        assert_eq!(result.events[0].text, "one,two");
    }

    #[test]
    fn ignores_dialogue_outside_the_events_section() {
        assert!(
            scan("[garbage]\nDialogue: 0,0:00:00.0,0:00:02.0,Line")
                .events
                .is_empty()
        );
    }
}

use super::{MAX_UNITS, timestamp};
use jni::{
    JNIEnv,
    objects::{JCharArray, JClass, JLongArray},
    sys::jlongArray,
};

type Span = [i64; 6];

fn white(unit: u16) -> bool {
    matches!(unit, 9..=13 | 28..=32 | 0x00a0 | 0x1680 | 0x2000..=0x200a | 0x2028 | 0x2029 | 0x202f | 0x205f | 0x3000)
}

fn trimmed(units: &[u16]) -> (usize, &[u16]) {
    let first = units
        .iter()
        .position(|&unit| !white(unit))
        .unwrap_or(units.len());
    let last = units
        .iter()
        .rposition(|&unit| !white(unit))
        .map_or(first, |i| i + 1);
    (first, &units[first..last])
}

fn equals_ascii(units: &[u16], ascii: &[u8]) -> bool {
    units.len() == ascii.len()
        && units.iter().zip(ascii).all(|(&unit, byte)| {
            u8::try_from(unit).is_ok_and(|value| value.eq_ignore_ascii_case(byte))
        })
}

fn field_time(field_start: usize, field: &[u16]) -> Option<(usize, usize, i64)> {
    let (leading, token) = trimmed(field);
    let (end, time, _) = timestamp(token, 0)?;
    (end == token.len()).then_some((field_start + leading, field_start + field.len(), time))
}

fn dialogue(
    line: &[u16],
    from: usize,
    field_count: usize,
    start: usize,
    end: usize,
) -> Option<Span> {
    let mut cursor = from;
    let mut a = None;
    let mut b = None;
    for (index, field) in line[from..]
        .splitn(field_count, |&unit| unit == 44)
        .enumerate()
    {
        if index == start {
            a = field_time(cursor, field);
        }
        if index == end {
            b = field_time(cursor, field);
        }
        if index >= start.max(end) {
            break;
        }
        cursor += field.len() + 1;
    }
    let (a_from, a_to, a_time) = a?;
    let (b_from, b_to, b_time) = b?;
    Some([
        a_from as i64,
        a_to as i64,
        b_from as i64,
        b_to as i64,
        a_time,
        b_time,
    ])
}

fn scan_ass(text: &[u16]) -> Option<Vec<Span>> {
    let mut events = false;
    let (mut fields, mut start, mut end) = (10, 1, 2);
    let mut spans = Vec::new();
    let mut next_line_start = 0;
    for line in text.split(|&unit| unit == 10) {
        let line_start = next_line_start;
        next_line_start += line.len() + 1;
        let (leading, trimmed_line) = trimmed(line);
        if trimmed_line.first() == Some(&91) && trimmed_line.last() == Some(&93) {
            // Unusual Unicode declaration names use Kotlin's ignoreCase rules.
            if trimmed_line.iter().any(|&unit| unit > 127) {
                return None;
            }
            events = equals_ascii(trimmed_line, b"[events]");
            continue;
        }
        if !events {
            continue;
        }
        let Some(colon) = trimmed_line.iter().take(9).position(|&unit| unit == 58) else {
            continue;
        };
        let prefix = &trimmed_line[..colon];
        if prefix.iter().any(|&unit| unit > 127) {
            return None;
        }
        if equals_ascii(prefix, b"format") {
            let (mut first_start, mut first_end) = (None, None);
            fields = 0;
            for field in trimmed_line[colon + 1..].split(|&unit| unit == 44) {
                let field = trimmed(field).1;
                if field.iter().any(|&unit| unit > 127) {
                    return None;
                }
                if first_start.is_none() && equals_ascii(field, b"start") {
                    first_start = Some(fields);
                }
                if first_end.is_none() && equals_ascii(field, b"end") {
                    first_end = Some(fields);
                }
                fields += 1;
            }
            start = first_start.unwrap_or(1);
            end = first_end.unwrap_or(2);
        } else if equals_ascii(prefix, b"dialogue")
            && let Some(mut row) = dialogue(line, leading + colon + 1, fields, start, end)
        {
            for position in &mut row[..4] {
                *position += line_start as i64;
            }
            spans.push(row);
        }
    }
    Some(spans)
}

pub fn ass_timing_for_parity(text: String) -> Result<Vec<String>, String> {
    let units: Vec<_> = text.encode_utf16().collect();
    Ok(scan_ass(&units)
        .unwrap_or_default()
        .iter()
        .map(|row| {
            row.iter()
                .map(ToString::to_string)
                .collect::<Vec<_>>()
                .join(":")
        })
        .collect())
}

fn scan_native<'local>(
    env: &JNIEnv<'local>,
    text: &JCharArray<'local>,
) -> Option<JLongArray<'local>> {
    let size = env.get_array_length(text).ok()? as usize;
    if size > MAX_UNITS {
        return None;
    }
    let mut units = vec![0_u16; size];
    env.get_char_array_region(text, 0, &mut units).ok()?;
    let wire: Vec<_> = scan_ass(&units)?.into_iter().flatten().collect();
    let output = env.new_long_array(i32::try_from(wire.len()).ok()?).ok()?;
    env.set_long_array_region(&output, 0, &wire).ok()?;
    Some(output)
}

#[expect(unsafe_code, reason = "JNI export name")]
// SAFETY: JNI resolves this exact symbol to DesktopAssTiming.scanNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopAssTiming_scanNative<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    text: JCharArray<'local>,
) -> jlongArray {
    scan_native(&env, &text).map_or(std::ptr::null_mut(), JLongArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::scan_ass;

    #[test]
    fn scans_reordered_fields_and_falls_back_for_unicode_declarations() {
        let normal: Vec<_> = "[Events]\nFormat: Text, End, Start\nDialogue: x, 00:02.5,  00:01.2 "
            .encode_utf16()
            .collect();
        let spans = scan_ass(&normal).unwrap();
        assert_eq!(&spans[0][4..], &[1200, 2500]);
        assert!(spans[0][0] > spans[0][2]);
        assert!(scan_ass(&"[Eventſ]".encode_utf16().collect::<Vec<_>>()).is_none());
    }
}

use jni::{
    JNIEnv,
    objects::{JCharArray, JClass, JIntArray},
    sys::jintArray,
};

const MAX_UNITS: usize = 4_000_000;
const MAX_CUES: usize = 128;

const LT: u16 = b'<' as u16;
const GT: u16 = b'>' as u16;
const AMP: u16 = b'&' as u16;
const SPACE: u16 = b' ' as u16;

fn ascii(unit: u16) -> u8 {
    u8::try_from(unit).unwrap_or(0xff)
}

fn digit_run(units: &[u16]) -> usize {
    units
        .iter()
        .take_while(|&&unit| ascii(unit).is_ascii_digit())
        .count()
}

fn skip_timestamp(units: &[u16]) -> Option<usize> {
    let first = digit_run(units);
    if first == 0 || units.get(first) != Some(&u16::from(b':')) {
        return None;
    }
    let second_start = first + 1;
    let second = digit_run(&units[second_start..]);
    let mut end = second_start + second;
    if units.get(end) == Some(&u16::from(b':')) {
        if !(1..=2).contains(&second) {
            return None;
        }
        end += 1;
        if digit_run(&units[end..]) != 2 {
            return None;
        }
        end += 2;
    } else if first > 2 || second != 2 {
        return None;
    }
    if units
        .get(end)
        .is_some_and(|&unit| matches!(ascii(unit), b'.' | b','))
    {
        end += 1;
        let fraction = digit_run(&units[end..]);
        if fraction == 0 {
            return None;
        }
        end += fraction;
    }
    (units.get(end) == Some(&GT)).then_some(end + 1)
}

fn skip_markup(units: &[u16]) -> Option<usize> {
    let start = usize::from(units.first() == Some(&u16::from(b'/')));
    let end = start
        + units[start..]
            .iter()
            .take_while(|&&unit| {
                let byte = ascii(unit);
                byte.is_ascii_alphanumeric() || matches!(byte, b'.' | b'_' | b'-')
            })
            .count();
    if end == start {
        return None;
    }
    match units.get(end).copied() {
        Some(GT) => Some(end + 1),
        Some(SPACE) => units[end..]
            .iter()
            .position(|&unit| unit == GT)
            .map(|i| end + i + 1),
        _ => None,
    }
}

fn strip_tags(input: &[u16], mut ending: impl FnMut(&[u16]) -> Option<usize>) -> Vec<u16> {
    let mut output = Vec::with_capacity(input.len());
    let mut index = 0;
    let last_close = input.iter().rposition(|&unit| unit == GT).unwrap_or(0);
    while index < input.len() {
        if input[index] == LT
            && index < last_close
            && let Some(length) = ending(&input[index + 1..])
        {
            index += length + 1;
        } else {
            output.push(input[index]);
            index += 1;
        }
    }
    output
}

fn starts_ascii(input: &[u16], code: &[u8]) -> bool {
    input
        .get(..code.len())
        .is_some_and(|head| head.iter().copied().eq(code.iter().copied().map(u16::from)))
}

fn decode_entities(units: &[u16]) -> Vec<u16> {
    let mut output = Vec::with_capacity(units.len());
    let mut cursor = 0;
    while cursor < units.len() {
        if units[cursor] != AMP {
            output.push(units[cursor]);
            cursor += 1;
            continue;
        }
        cursor += 1;
        if starts_ascii(&units[cursor..], b"nbsp;") {
            output.push(SPACE);
            cursor += 5;
            continue;
        }
        if starts_ascii(&units[cursor..], b"amp;") {
            cursor += 4;
        }
        if let Some((name, value)) = [
            (b"lt;".as_slice(), LT),
            (b"gt;", GT),
            (b"quot;", u16::from(b'"')),
        ]
        .into_iter()
        .find(|(name, _)| starts_ascii(&units[cursor..], name))
        {
            output.push(value);
            cursor += name.len();
        } else {
            output.push(AMP);
        }
    }
    output
}

fn kotlin_space(unit: u16) -> bool {
    matches!(unit, 9..=13 | 0x1c..=0x20 | 0xa0 | 0x1680 | 0x2000..=0x200a |
        0x2028 | 0x2029 | 0x202f | 0x205f | 0x3000)
}

fn append_text(text: &[u16], output: &mut Vec<u16>) {
    let no_markup = text
        .contains(&LT)
        .then(|| strip_tags(&strip_tags(text, skip_timestamp), skip_markup));
    let text = no_markup.as_deref().unwrap_or(text);
    let decoded = text.contains(&AMP).then(|| decode_entities(text));
    let text = decoded.as_deref().unwrap_or(text);
    let first_cue_unit = output.len();
    for line in text.split(|&unit| matches!(unit, 10 | 13)) {
        let Some(first) = line.iter().position(|&unit| !kotlin_space(unit)) else {
            continue;
        };
        let last = line
            .iter()
            .rposition(|&unit| !kotlin_space(unit))
            .unwrap_or(first);
        if output.len() > first_cue_unit {
            output.push(10);
        }
        let mut horizontal_space = false;
        for &unit in &line[first..=last] {
            let space = matches!(unit, 9 | SPACE);
            if !space || !horizontal_space {
                output.push(if space { SPACE } else { unit });
            }
            horizontal_space = space;
        }
    }
}

pub fn normalize_subtitle_text(text: &str) -> String {
    let input: Vec<_> = text.encode_utf16().collect();
    let mut output = Vec::new();
    append_text(&input, &mut output);
    String::from_utf16_lossy(&output)
}

pub fn cue_text_for_parity(text: String) -> Result<String, String> {
    Ok(normalize_subtitle_text(&text))
}

fn normalize_batch(text: &[u16], input_ends: &[i32]) -> Option<(Vec<u16>, Vec<i32>)> {
    let mut output = Vec::with_capacity(text.len());
    let mut ends = Vec::with_capacity(input_ends.len());
    let mut start = 0;
    for &end in input_ends {
        let end = usize::try_from(end).ok()?;
        append_text(text.get(start..end)?, &mut output);
        ends.push(i32::try_from(output.len()).ok()?);
        start = end;
    }
    (start == text.len()).then_some((output, ends))
}

fn native<'local>(
    env: &JNIEnv<'local>,
    text: &JCharArray<'local>,
    ends: &JIntArray<'local>,
) -> Option<JIntArray<'local>> {
    let length = env.get_array_length(text).ok()? as usize;
    let count = env.get_array_length(ends).ok()? as usize;
    if length > MAX_UNITS || count > MAX_CUES {
        return None;
    }
    let mut units = vec![0; length];
    let mut input_ends = vec![0; count];
    env.get_char_array_region(text, 0, &mut units).ok()?;
    env.get_int_array_region(ends, 0, &mut input_ends).ok()?;
    let (output, output_ends) = normalize_batch(&units, &input_ends)?;
    let result = env.new_int_array(count as i32).ok()?;
    env.set_int_array_region(&result, 0, &output_ends).ok()?;
    env.set_char_array_region(text, 0, &output).ok()?;
    Some(result)
}

// SAFETY: JNI resolves this unique export to DesktopCueText.normalizeNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopCueText_normalizeNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    text: JCharArray<'local>,
    ends: JIntArray<'local>,
) -> jintArray {
    native(&env, &text, &ends).map_or(std::ptr::null_mut(), JIntArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::normalize_batch;

    #[test]
    fn retains_empty_cue_boundaries_and_normalizes_entities_in_order() {
        let first: Vec<_> = "<1:02.3><i>🟢</i>&amp;lt;".encode_utf16().collect();
        let second: Vec<_> = "   ".encode_utf16().collect();
        let text = [first.clone(), second].concat();
        let (out, ends) = normalize_batch(&text, &[first.len() as i32, text.len() as i32]).unwrap();
        assert_eq!(String::from_utf16(&out).unwrap(), "🟢<");
        assert_eq!(ends, [3, 3]);
    }

    #[test]
    fn preserves_unpaired_surrogates_and_rejects_missing_boundaries() {
        assert_eq!(
            normalize_batch(&[0xd800, 65], &[2]),
            Some((vec![0xd800, 65], vec![2]))
        );
        assert!(normalize_batch(&[65, 66], &[1]).is_none());
    }
}

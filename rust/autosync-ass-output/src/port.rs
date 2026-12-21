use jni::{
    JNIEnv,
    objects::{JCharArray, JClass, JLongArray},
    sys::jcharArray,
};

const MAX_UNITS: usize = 4_000_000;
const ROW_SIZE: usize = 6;

fn append_decimal(output: &mut Vec<u16>, value: i64, width: usize) {
    let mut digits = [0_u16; 20];
    let mut first = digits.len();
    let mut remaining = value.unsigned_abs();
    loop {
        first -= 1;
        digits[first] = b'0' as u16 + (remaining % 10) as u16;
        remaining /= 10;
        if remaining == 0 {
            break;
        }
    }
    if value < 0 {
        first -= 1;
        digits[first] = b'-' as u16;
    }
    let width_needed = width.saturating_sub(digits.len() - first);
    output.extend(std::iter::repeat_n(b'0' as u16, width_needed));
    output.extend_from_slice(&digits[first..]);
}

fn append_time(out: &mut Vec<u16>, millis: i64) {
    let centis = millis.wrapping_add(5) / 10;
    let hours = centis / 360_000;
    let minutes = (centis / 6_000) % 60;
    let seconds = (centis / 100) % 60;
    let fraction = centis % 100;
    if (0..10).contains(&hours) && centis >= 0 {
        let digit = |value: i64| u16::from(b'0') + value as u16;
        let colon = u16::from(b':');
        out.extend_from_slice(&[
            digit(hours),
            colon,
            digit(minutes / 10),
            digit(minutes % 10),
            colon,
            digit(seconds / 10),
            digit(seconds % 10),
            u16::from(b'.'),
            digit(fraction / 10),
            digit(fraction % 10),
        ]);
        return;
    }
    append_decimal(out, hours, 1);
    out.push(b':' as u16);
    append_decimal(out, minutes, 2);
    out.push(b':' as u16);
    append_decimal(out, seconds, 2);
    out.push(b'.' as u16);
    append_decimal(out, fraction, 2);
}

fn rewrite(text: &[u16], edits: &[i64]) -> Option<Vec<u16>> {
    let (rows, trailing) = edits.as_chunks::<ROW_SIZE>();
    if !trailing.is_empty() {
        return None;
    }
    let mut output = Vec::with_capacity(text.len());
    let mut cursor = 0;
    for &[a, b, c, d, start, end] in rows {
        if a < cursor as i64
            || c < cursor as i64
            || a > b
            || c > d
            || b.max(d) > text.len() as i64
            || (a < c && b > c)
            || (c < a && d > a)
        {
            return None;
        }
        let end = end.max(start.wrapping_add(10));
        let mut apply = |from: i64, to: i64, time| {
            output.extend_from_slice(&text[cursor..from as usize]);
            append_time(&mut output, time);
            cursor = to as usize;
        };
        if a == c {
            apply(c, d, end);
        } else if a < c {
            apply(a, b, start);
            apply(c, d, end);
        } else {
            apply(c, d, end);
            apply(a, b, start);
        }
    }
    output.extend_from_slice(&text[cursor..]);
    Some(output)
}

pub fn ass_output_for_parity(text: String, edit_text: String) -> Result<Vec<String>, String> {
    let units: Vec<_> = text.encode_utf16().collect();
    let edits: Vec<i64> = edit_text
        .split(',')
        .filter_map(|part| part.parse().ok())
        .collect();
    Ok(rewrite(&units, &edits)
        .map_or_else(Vec::new, |value| vec![String::from_utf16_lossy(&value)]))
}

fn native_rewrite<'local>(
    env: &JNIEnv<'local>,
    text: &JCharArray<'local>,
    edits: &JLongArray<'local>,
) -> Option<JCharArray<'local>> {
    let text_len = env.get_array_length(text).ok()? as usize;
    let edit_len = env.get_array_length(edits).ok()? as usize;
    if text_len > MAX_UNITS || edit_len > ROW_SIZE * 100_000 {
        return None;
    }
    let mut units = vec![0; text_len];
    let mut fields = vec![0; edit_len];
    env.get_char_array_region(text, 0, &mut units).ok()?;
    env.get_long_array_region(edits, 0, &mut fields).ok()?;
    let result = rewrite(&units, &fields)?;
    let output = env.new_char_array(i32::try_from(result.len()).ok()?).ok()?;
    env.set_char_array_region(&output, 0, &result).ok()?;
    Some(output)
}

// SAFETY: JNI resolves this unique export to DesktopAssOutput.rewriteNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopAssOutput_rewriteNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    text: JCharArray<'local>,
    edits: JLongArray<'local>,
) -> jcharArray {
    native_rewrite(&env, &text, &edits).map_or(std::ptr::null_mut(), JCharArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::rewrite;

    #[test]
    fn keeps_surrogates_and_uses_end_time_in_a_shared_field() {
        assert_eq!(
            rewrite(&[0xd800, 65, 0xdfff], &[1, 2, 1, 2, 5, 5]).unwrap(),
            [
                vec![0xd800],
                "0:00:00.02".encode_utf16().collect(),
                vec![0xdfff]
            ]
            .concat()
        );
    }

    #[test]
    fn rejects_overlapping_fields() {
        assert!(rewrite(&[0; 5], &[0, 4, 2, 5, 0, 0]).is_none());
    }
}

use jni::{
    JNIEnv,
    objects::{JCharArray, JClass, JLongArray},
    sys::jcharArray,
};

const ROW_FIELDS: usize = 11;
const MAX_TEXT_UNITS: usize = 4_000_000;
const MAX_ROWS: usize = 100_000;

fn push_padded(out: &mut Vec<u16>, value: i64, width: usize) {
    let digits = value.to_string();
    out.extend(std::iter::repeat_n(
        u16::from(b'0'),
        width.saturating_sub(digits.len()),
    ));
    out.extend(digits.bytes().map(u16::from));
}

fn append_time(out: &mut Vec<u16>, ms: i64, style: i64) {
    let hours = ms / 3_600_000;
    let minutes = (ms / 60_000) % 60;
    let seconds = (ms / 1_000) % 60;
    let millis = ms % 1_000;
    let separator = u16::from(if style & 2 != 0 { b'.' } else { b',' });
    let colon = u16::from(b':');
    let show_hours = style & 1 != 0 || hours > 0;
    if ms >= 0 && hours < 100 {
        let digit = |value: i64| u16::from(b'0') + value as u16;
        if show_hours {
            out.extend_from_slice(&[digit(hours / 10), digit(hours % 10), colon]);
        }
        out.extend_from_slice(&[
            digit(minutes / 10),
            digit(minutes % 10),
            colon,
            digit(seconds / 10),
            digit(seconds % 10),
            separator,
            digit(millis / 100),
            digit(millis / 10 % 10),
            digit(millis % 10),
        ]);
    } else {
        if show_hours {
            push_padded(out, hours, 2);
            out.push(colon);
        }
        push_padded(out, minutes, 2);
        out.push(colon);
        push_padded(out, seconds, 2);
        out.push(separator);
        push_padded(out, millis, 3);
    }
}

fn rewrite(text: &[u16], edits: &[i64]) -> Option<Vec<u16>> {
    let (rows, trailing) = edits.as_chunks::<ROW_FIELDS>();
    if !trailing.is_empty() {
        return None;
    }
    let mut out = Vec::with_capacity(text.len());
    let mut lines = text.split(|&c| c == u16::from(b'\n')).enumerate();
    let mut cursor = 0;
    let mut line_start = 0;
    for (
        index,
        &[
            line,
            a,
            b,
            c,
            d,
            old_end,
            start,
            end,
            start_style,
            end_style,
            _,
        ],
    ) in rows.iter().enumerate()
    {
        let line = usize::try_from(line).ok()?;
        let line_len = loop {
            let (current, contents) = lines.next()?;
            if current == line {
                break contents.len();
            }
            if current > line {
                return None;
            }
            line_start += contents.len() + 1;
        };
        if a < 0 || a > b || b > c || c > d || d > line_len as i64 {
            return None;
        }
        let mut end = end.max(start.wrapping_add(1));
        if let Some(next) = rows.get(index + 1)
            && old_end <= next[10]
            && next[6] > start
            && next[6] < end
        {
            end = next[6];
        }
        let a = line_start + a as usize;
        let b = line_start + b as usize;
        let c = line_start + c as usize;
        let d = line_start + d as usize;
        out.extend_from_slice(&text[cursor..a]);
        append_time(&mut out, start, start_style);
        out.extend_from_slice(&text[b..c]);
        append_time(&mut out, end, end_style);
        cursor = d;
        line_start += line_len + 1;
    }
    out.extend_from_slice(&text[cursor..]);
    Some(out)
}

pub fn arrow_output_for_parity(text: String, edit_text: String) -> Result<Vec<String>, String> {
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
    if text_len > MAX_TEXT_UNITS || edit_len > ROW_FIELDS * MAX_ROWS {
        return None;
    }
    let mut units = vec![0; text_len];
    let mut fields = vec![0; edit_len];
    env.get_char_array_region(text, 0, &mut units).ok()?;
    env.get_long_array_region(edits, 0, &mut fields).ok()?;
    let rewritten = rewrite(&units, &fields)?;
    let output = env
        .new_char_array(i32::try_from(rewritten.len()).ok()?)
        .ok()?;
    env.set_char_array_region(&output, 0, &rewritten).ok()?;
    Some(output)
}

// SAFETY: JNI resolves this unique export to DesktopArrowOutput.rewriteNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopArrowOutput_rewriteNative<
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
    fn preserves_utf16_and_trims_only_new_overlaps() {
        let input = [0xd800, 65, 32, 66, 10, 67, 32, 68, 0xdfff];
        let rows = [
            0, 1, 2, 3, 4, 500, 1000, 5000, 0, 2, 0, 1, 0, 1, 2, 3, 800, 3000, 3100, 1, 0, 500,
        ];
        let expected: Vec<_> = [0xd800]
            .into_iter()
            .chain("00:01,000 00:03.000\n00:00:03,000 00:03,100".encode_utf16())
            .chain([0xdfff])
            .collect();
        assert_eq!(rewrite(&input, &rows), Some(expected));
        let mut original_overlap = rows;
        original_overlap[5] = 501;
        let retimed = rewrite(&input, &original_overlap).unwrap();
        assert!(String::from_utf16_lossy(&retimed).contains("00:05.000"));
    }

    #[test]
    fn rejects_nonmonotonic_lines_or_crossline_offsets() {
        let row = [0, 0, 1, 1, 2, 0, 0, 0, 0, 0, 0];
        assert!(rewrite(&[65, 10, 66], &row).is_none());
        assert!(rewrite(&[65, 66], &[row, row].concat()).is_none());
    }
}

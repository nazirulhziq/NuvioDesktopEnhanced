use jni::{
    JNIEnv,
    objects::{JCharArray, JClass, JLongArray},
    sys::jlongArray,
};

#[path = "ass.rs"]
mod ass;
pub fn ass_timing_for_parity(text: String) -> Result<Vec<String>, String> {
    ass::ass_timing_for_parity(text)
}

const MAX_UNITS: usize = 4_000_000;
type Line = [i64; 9];

fn digits(line: &[u16], start: usize) -> usize {
    start
        + line[start..]
            .iter()
            .take_while(|&&c| (48..=57).contains(&c))
            .count()
}

fn spaces(line: &[u16], start: usize) -> usize {
    start
        + line[start..]
            .iter()
            .take_while(|&&c| matches!(c, 9..=13 | 32))
            .count()
}

fn number(units: &[u16]) -> i64 {
    units
        .iter()
        .try_fold(0_i64, |v, &unit| {
            v.checked_mul(10)?.checked_add(i64::from(unit - 48))
        })
        .unwrap_or(0)
}

fn timestamp(line: &[u16], start: usize) -> Option<(usize, i64, i64)> {
    let first_end = digits(line, start);
    if first_end == start || line.get(first_end) != Some(&58) {
        return None;
    }
    let next = first_end + 1;
    let next_end = digits(line, next);
    let hours_form = (1..=2).contains(&(next_end - next))
        && line.get(next_end) == Some(&58)
        && digits(line, next_end + 1) - (next_end + 1) >= 2;
    let (hours, minutes, seconds_at) = if hours_form {
        (
            number(&line[start..first_end]),
            number(&line[next..next_end]),
            next_end + 1,
        )
    } else if first_end - start <= 2 && next_end - next >= 2 {
        (0, number(&line[start..first_end]), next)
    } else {
        return None;
    };
    let seconds = number(&line[seconds_at..seconds_at + 2]);
    let mut end = seconds_at + 2;
    let mut style = i64::from(hours_form);
    let mut fraction = 0;
    if matches!(line.get(end), Some(44 | 46)) {
        let fraction_end = digits(line, end + 1);
        if fraction_end > end + 1 {
            style += 2 * i64::from(line[end] == 46);
            let len = (fraction_end - end - 1).min(3);
            fraction = number(&line[end + 1..end + 1 + len]) * [1, 100, 10, 1][len];
            end = fraction_end;
        }
    }
    let whole = hours
        .wrapping_mul(3600)
        .wrapping_add(minutes * 60 + seconds);
    Some((end, whole.wrapping_mul(1000).wrapping_add(fraction), style))
}

fn line_span(index: usize, line: &[u16]) -> Option<Line> {
    let start_at = spaces(line, 0);
    let (start_end, start_ms, start_style) = timestamp(line, start_at)?;
    let arrow = spaces(line, start_end);
    if line.get(arrow..arrow + 3) != Some(&[45, 45, 62]) {
        return None;
    }
    let end_at = spaces(line, arrow + 3);
    let (end_end, end_ms, end_style) = timestamp(line, end_at)?;
    if line[end_end..]
        .iter()
        .any(|c| matches!(c, 10 | 13 | 0x85 | 0x2028 | 0x2029))
    {
        return None;
    }
    Some([
        index as i64,
        start_at as i64,
        start_end as i64,
        end_at as i64,
        end_end as i64,
        start_ms,
        end_ms,
        start_style,
        end_style,
    ])
}

fn scan(text: &[u16]) -> impl Iterator<Item = Line> {
    text.split(|&unit| unit == 10)
        .enumerate()
        .filter_map(|(index, line)| line_span(index, line))
}

pub fn arrow_timing_for_parity(text: String) -> Result<Vec<String>, String> {
    let units: Vec<_> = text.encode_utf16().collect();
    Ok(scan(&units)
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
    let wire: Vec<_> = scan(&units).flatten().collect();
    let output = env.new_long_array(i32::try_from(wire.len()).ok()?).ok()?;
    env.set_long_array_region(&output, 0, &wire).ok()?;
    Some(output)
}

// SAFETY: JNI resolves this unique symbol to DesktopArrowTiming.scanNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopArrowTiming_scanNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    text: JCharArray<'local>,
) -> jlongArray {
    scan_native(&env, &text).map_or(std::ptr::null_mut(), JLongArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::arrow_timing_for_parity;

    #[test]
    fn keeps_utf16_spans_and_fraction_style() {
        assert_eq!(
            arrow_timing_for_parity(" 01:02.1 --> 1:03:04,000 settings 🟢".into()),
            Ok(vec!["0:1:8:13:24:62100:3784000:2:1".into()])
        );
    }
    #[test]
    fn rejects_non_ascii_digits_and_unicode_line_terminators() {
        assert_eq!(
            arrow_timing_for_parity("٠١:٠٢ --> 00:02\n00:01 --> 00:02\u{2028}".into()),
            Ok(vec![])
        );
    }
}

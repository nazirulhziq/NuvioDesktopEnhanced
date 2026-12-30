use jni::{
    JNIEnv,
    objects::{JBooleanArray, JClass, JIntArray, JLongArray},
    sys::jlongArray,
};

const MICROSECONDS: i64 = 1_000_000;
const MAX_SAMPLES: usize = 1_000_000;

fn remainder(a: i64, b: i64) -> Option<i64> {
    (b != 0).then(|| a.wrapping_rem(b))
}

fn divide(a: i64, b: i64) -> Option<i64> {
    (b != 0).then(|| a.wrapping_div(b))
}

fn gcd(mut a: i64, mut b: i64) -> i64 {
    while b != 0 {
        (a, b) = (b, a.wrapping_rem(b));
    }
    if a == 0 { 1 } else { a }
}

fn scale(value: i64, multiplier: i64, divisor: i64) -> Option<i64> {
    if value == 0 || multiplier == 0 {
        return Some(0);
    }
    if divisor >= multiplier && remainder(divisor, multiplier)? == 0 {
        return divide(value, divide(divisor, multiplier)?);
    }
    if divisor < multiplier && remainder(multiplier, divisor)? == 0 {
        return Some(value.saturating_mul(divide(multiplier, divisor)?));
    }
    if divisor >= value && remainder(divisor, value)? == 0 {
        return divide(multiplier, divide(divisor, value)?);
    }
    if divisor < value && remainder(value, divisor)? == 0 {
        return Some(multiplier.saturating_mul(divide(value, divisor)?));
    }
    let numerator = value.saturating_mul(multiplier);
    if numerator != i64::MAX && numerator != i64::MIN {
        return divide(numerator, divisor);
    }
    let common = gcd(multiplier.wrapping_abs(), divisor.wrapping_abs());
    let multiplier = divide(multiplier, common)?;
    let divisor = divide(divisor, common)?;
    let common = gcd(value.wrapping_abs(), divisor.wrapping_abs());
    let value = divide(value, common)?;
    let divisor = divide(divisor, common)?;
    let numerator = value.saturating_mul(multiplier);
    if numerator != i64::MAX && numerator != i64::MIN {
        return divide(numerator, divisor);
    }
    Some((value as f64 * (multiplier as f64 / divisor as f64)) as i64)
}

fn binary_search(values: &[i64], value: i64) -> Result<usize, usize> {
    let mut low = 0;
    let mut high = values.len();
    while low < high {
        let mid = low + (high - low - 1) / 2;
        match values[mid].cmp(&value) {
            std::cmp::Ordering::Less => low = mid + 1,
            std::cmp::Ordering::Greater => high = mid,
            std::cmp::Ordering::Equal => return Ok(mid),
        }
    }
    Err(low)
}

fn edit_start(values: &[i64], value: i64) -> usize {
    match binary_search(values, value) {
        Ok(mut index) => {
            while index > 0 && values[index - 1] == value {
                index -= 1;
            }
            index
        }
        Err(index) => index.saturating_sub(1),
    }
}

fn edit_end(values: &[i64], value: i64) -> usize {
    match binary_search(values, value) {
        Ok(mut index) => {
            index += 1;
            while index < values.len() && values[index] == value {
                index += 1;
            }
            index
        }
        Err(index) => index,
    }
}

fn apply(timestamps: &[i64], sizes: &[i32], keys: &[u8], config: &[i64]) -> Option<Vec<i64>> {
    let &[
        duration,
        timescale,
        movie_timescale,
        has_edits,
        ref edits @ ..,
    ] = config
    else {
        return None;
    };
    let (edits, trailing) = edits.as_chunks::<2>();
    if timestamps.len() != sizes.len()
        || timestamps.len() != keys.len()
        || timestamps.len() > MAX_SAMPLES
        || !trailing.is_empty()
    {
        return None;
    }
    let duration_us = scale(duration, MICROSECONDS, timescale)?;
    if has_edits == 0 || matches!(edits, [[0, _]]) {
        let shift = if has_edits == 0 { 0 } else { edits[0][1] };
        let mut output = Vec::with_capacity(1 + timestamps.len() * 2);
        output.push(if has_edits == 0 {
            duration_us
        } else {
            scale(duration.wrapping_sub(shift), MICROSECONDS, timescale)?
        });
        for (&time, &size) in timestamps.iter().zip(sizes) {
            output.extend([
                scale(time.wrapping_sub(shift), MICROSECONDS, timescale)?,
                i64::from(size),
            ]);
        }
        return Some(output);
    }

    let mut ranges = Vec::with_capacity(edits.len());
    let mut count = 0i32;
    for &[edit_duration, media_time] in edits {
        if media_time == -1 {
            ranges.push((0, 0));
            continue;
        }
        let edit_duration = scale(edit_duration, timescale, movie_timescale)?;
        let initial_start = edit_start(timestamps, media_time);
        let end = edit_end(timestamps, media_time.wrapping_add(edit_duration));
        let mut start = initial_start;
        while *keys.get(start)? == 0 && start > 0 {
            start -= 1;
        }
        if keys[start] == 0 {
            start = initial_start;
            while start < end && keys[start] == 0 {
                start += 1;
            }
        }
        count = count.wrapping_add(end as i32 - start as i32);
        ranges.push((start, end));
    }

    let count = usize::try_from(count).ok()?;
    if count > MAX_SAMPLES {
        return None;
    }
    let mut output = Vec::with_capacity(1 + count * 2);
    output.push(0);
    let mut pts = 0i64;
    for (&[edit_duration, media_time], (start, end)) in edits.iter().zip(ranges) {
        if start < end {
            let pts_us = scale(pts, MICROSECONDS, movie_timescale)?;
            for index in start..end {
                if output.len() > count * 2 {
                    return None;
                }
                let time = scale(
                    timestamps[index].wrapping_sub(media_time),
                    MICROSECONDS,
                    timescale,
                )?;
                output.extend([pts_us.wrapping_add(time), i64::from(sizes[index])]);
            }
        }
        pts = pts.wrapping_add(edit_duration);
    }
    output[0] = scale(pts, MICROSECONDS, movie_timescale)?;
    output.resize(1 + count * 2, 0);
    Some(output)
}

pub fn mp4_subtitle_edits_for_parity(
    samples: String,
    configuration: String,
) -> Result<Vec<i64>, String> {
    let parse = |value: &str| {
        value
            .split(',')
            .filter_map(|token| token.parse::<i64>().ok())
            .collect::<Vec<_>>()
    };
    let input = parse(&samples);
    let (rows, trailing) = input.as_chunks::<3>();
    if !trailing.is_empty() {
        return Ok(vec![i64::MIN]);
    }
    let timestamps: Vec<_> = rows.iter().map(|row| row[0]).collect();
    let sizes: Vec<_> = rows.iter().map(|row| row[1] as i32).collect();
    let keys: Vec<_> = rows.iter().map(|row| u8::from(row[2] != 0)).collect();
    Ok(apply(&timestamps, &sizes, &keys, &parse(&configuration)).unwrap_or_else(|| vec![i64::MIN]))
}

fn native<'local>(
    env: &JNIEnv<'local>,
    timestamps: &JLongArray<'local>,
    sizes: &JIntArray<'local>,
    keys: &JBooleanArray<'local>,
    config: &JLongArray<'local>,
) -> Option<JLongArray<'local>> {
    let count = env.get_array_length(timestamps).ok()?;
    let config_len = env.get_array_length(config).ok()?;
    if count as usize > MAX_SAMPLES
        || config_len > 16_388
        || env.get_array_length(sizes).ok()? != count
        || env.get_array_length(keys).ok()? != count
    {
        return None;
    }
    let mut times = vec![0; count as usize];
    let mut size_values = vec![0; count as usize];
    let mut key_values = vec![0; count as usize];
    let mut settings = vec![0; config_len as usize];
    env.get_long_array_region(timestamps, 0, &mut times).ok()?;
    env.get_int_array_region(sizes, 0, &mut size_values).ok()?;
    env.get_boolean_array_region(keys, 0, &mut key_values)
        .ok()?;
    env.get_long_array_region(config, 0, &mut settings).ok()?;
    let result = apply(&times, &size_values, &key_values, &settings)?;
    let output = env.new_long_array(i32::try_from(result.len()).ok()?).ok()?;
    env.set_long_array_region(&output, 0, &result).ok()?;
    Some(output)
}

// SAFETY: JNI resolves this export to DesktopMp4SubtitleEdits.applyNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopMp4SubtitleEdits_applyNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    timestamps: JLongArray<'local>,
    sizes: JIntArray<'local>,
    keys: JBooleanArray<'local>,
    config: JLongArray<'local>,
) -> jlongArray {
    native(&env, &timestamps, &sizes, &keys, &config)
        .map_or(std::ptr::null_mut(), JLongArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::{apply, scale};

    #[test]
    fn preserves_gaps_and_cues_starting_on_edit_end() {
        let output = apply(
            &[0, 1000, 2000],
            &[11, 22, 33],
            &[1, 1, 1],
            &[3000, 1000, 1000, 1, 200, -1, 1000, 0],
        );
        assert_eq!(output, Some(vec![1_200_000, 200_000, 11, 1_200_000, 22]));
    }

    #[test]
    fn zero_duration_shifts_all_samples_and_scales_signed_timestamps() {
        assert_eq!(
            apply(&[0, 500], &[2, 3], &[1, 1], &[1000, 1000, 1000, 1, 0, 200]),
            Some(vec![800_000, -200_000, 2, 300_000, 3])
        );
        assert_eq!(scale(-7, 7, 3), Some(-16));
    }
}

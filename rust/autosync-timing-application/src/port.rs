use autosync_local_shift::port::filtered_shifts;
use jni::JNIEnv;
use jni::objects::{JClass, JLongArray};
use jni::sys::jlongArray;

fn rounded_nonnegative(time: f64) -> i64 {
    if time <= 0.0 {
        return 0;
    }
    let whole = time as i64;
    whole.saturating_add(i64::from(time - whole as f64 >= 0.5))
}

fn apply_timing(
    original: &[i64],
    anchors: &[i64],
    transformed: impl Fn(usize, [i64; 2]) -> [f64; 2],
) -> Option<Vec<i64>> {
    let (original, odd_time) = original.as_chunks::<2>();
    let (anchors, incomplete_anchor) = anchors.as_chunks::<3>();
    if !odd_time.is_empty() || !incomplete_anchor.is_empty() {
        return None;
    }
    let mut previous_anchor_end = 0;
    for &[first, count, _] in anchors {
        let first = usize::try_from(first).ok()?;
        if !(1..=3).contains(&count) || first < previous_anchor_end {
            return None;
        }
        previous_anchor_end = first.checked_add(count as usize)?;
        if previous_anchor_end > original.len() {
            return None;
        }
    }

    let mut result: Vec<i64> = Vec::with_capacity(original.len() * 2);
    let mut next_anchor = anchors.iter().peekable();
    let mut group_end = 0;
    let mut group_shift = 0;
    for (index, &source) in original.iter().enumerate() {
        if let Some(&&[first, count, shift]) = next_anchor.peek()
            && first as usize == index
        {
            group_end = index + count as usize;
            group_shift = shift;
            next_anchor.next();
        }
        let [start, end] = transformed(index, source);
        if start.is_nan() || end.is_nan() {
            return None;
        }
        let mut start = rounded_nonnegative(start);
        let mut end = rounded_nonnegative(end).max(start.wrapping_add(1));
        if index < group_end {
            let duration = end.wrapping_sub(start).max(1);
            start = start.wrapping_add(group_shift).max(0);
            end = start.wrapping_add(duration);
        }
        if let [.., previous_start, previous_end] = result.as_mut_slice() {
            start = start.max(*previous_start);
            if original[index - 1][1] <= source[0]
                && *previous_end > start
                && start > *previous_start
            {
                *previous_end = start;
            }
        }
        end = end.max(start.wrapping_add(1));
        result.extend([start, end]);
    }
    Some(result)
}

pub fn cue_timing_for_parity(
    original_text: String,
    transformed_text: String,
    anchor_text: String,
) -> Result<Vec<String>, String> {
    let parse = |text: String| {
        text.split(',')
            .filter_map(|part| part.parse::<i64>().ok())
            .collect::<Vec<_>>()
    };
    let original = parse(original_text);
    let transformed = parse(transformed_text);
    let (transformed, trailing) = transformed.as_chunks::<2>();
    if !trailing.is_empty() {
        return Ok(Vec::new());
    }
    if transformed.len() * 2 != original.len() {
        return Ok(Vec::new());
    }
    Ok(apply_timing(&original, &parse(anchor_text), |index, _| {
        transformed[index].map(|time| time as f64 / 2.0)
    })
    .map_or_else(Vec::new, |times| {
        times.into_iter().map(|time| time.to_string()).collect()
    }))
}
fn read_longs(env: &JNIEnv<'_>, array: &JLongArray<'_>) -> Option<Vec<i64>> {
    let mut values = vec![0; env.get_array_length(array).ok()? as usize];
    env.get_long_array_region(array, 0, &mut values).ok()?;
    Some(values)
}

fn native_timing<'local>(
    env: &JNIEnv<'local>,
    original: &JLongArray<'local>,
    scale: f64,
    intercept: f64,
    anchors: &JLongArray<'local>,
) -> Option<JLongArray<'local>> {
    let original = read_longs(env, original)?;
    let mut anchors = read_longs(env, anchors)?;
    let (original_cues, odd_time) = original.as_chunks::<2>();
    let (groups, incomplete_anchor) = anchors.as_chunks_mut::<3>();
    if !odd_time.is_empty()
        || !incomplete_anchor.is_empty()
        || !scale.is_finite()
        || !intercept.is_finite()
    {
        return None;
    }
    let transform = |time: i64| time as f64 * scale + intercept;
    let raw_shifts = groups
        .iter()
        .map(|&[first, _, reference_start]| {
            let first = usize::try_from(first).ok()?;
            let mapped = transform(original_cues.get(first)?[0]);
            Some(reference_start.wrapping_sub(rounded_nonnegative(mapped)))
        })
        .collect::<Option<Vec<_>>>()?;
    // When every raw shift lies within 250 ms of every other one, the
    // local median cannot change any of them.
    let range = raw_shifts.iter().fold(None, |range, &shift| {
        let (min, max) = range.unwrap_or((shift, shift));
        Some((shift.min(min), shift.max(max)))
    });
    let stable = range.is_none_or(|(min, max)| max.saturating_sub(min) <= 250);
    if stable {
        for (group, shift) in groups.iter_mut().zip(raw_shifts) {
            group[2] = shift;
        }
    } else {
        for (group, shift) in groups.iter_mut().zip(filtered_shifts(&raw_shifts)) {
            group[2] = shift;
        }
    }
    let result = apply_timing(&original, &anchors, |_, pair| pair.map(transform))?;
    let array = env.new_long_array(i32::try_from(result.len()).ok()?).ok()?;
    env.set_long_array_region(&array, 0, &result).ok()?;
    Some(array)
}

// SAFETY: JNI resolves this unique symbol to DesktopCueTimingApplication.applyAnchoredNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopCueTimingApplication_applyAnchoredNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    original: JLongArray<'local>,
    scale: f64,
    intercept: f64,
    anchors: JLongArray<'local>,
) -> jlongArray {
    native_timing(&env, &original, scale, intercept, &anchors)
        .map_or(std::ptr::null_mut(), JLongArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::{apply_timing, rounded_nonnegative};

    #[test]
    fn protects_existing_overlaps_and_trims_new_ones() {
        assert_eq!(
            apply_timing(&[0, 20, 12, 30, 35, 50], &[1, 1, 14], |_, pair| pair
                .map(|time| time as f64)),
            Some(vec![0, 20, 26, 35, 35, 50]),
        );
        assert_eq!(
            apply_timing(&[0, 20, 12, 30], &[0, 1, 3], |_, pair| pair
                .map(|time| time as f64)),
            Some(vec![3, 23, 12, 30]),
        );
    }

    #[test]
    fn rounds_half_up_and_saturates_like_kotlin() {
        assert_eq!(rounded_nonnegative(0.5_f64.next_down()), 0);
        assert_eq!(rounded_nonnegative(0.5), 1);
        assert_eq!(rounded_nonnegative(f64::INFINITY), i64::MAX);
    }
}

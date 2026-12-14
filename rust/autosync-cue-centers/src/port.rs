use jni::JNIEnv;
use jni::objects::{JClass, JDoubleArray, JIntArray};
use jni::sys::jintArray;

fn lower_bound(reference: &[i64], time: i64) -> usize {
    let mut low = 0;
    let mut high = reference.len();
    while low < high {
        let mid = low + (high - low) / 2;
        if reference[mid] < time {
            low = mid + 1;
        } else {
            high = mid;
        }
    }
    low
}

fn rounded_time(time: f64) -> i64 {
    // A separate fractional comparison matches Kotlin's half-up rounding
    // even immediately below 0.5. Float-to-int casts saturate in Rust.
    let floor = time.floor();
    let rounded = if time - floor >= 0.5 {
        floor + 1.0
    } else {
        floor
    };
    (rounded as i64).max(0)
}

fn centers(reference: &[i64], target: &[f64], end: f64) -> impl Iterator<Item = usize> {
    let scan = reference.len() <= target.len().saturating_mul(4) && reference.is_sorted();
    let mut center = 0;
    let mut previous = 0;
    target
        .iter()
        .copied()
        .chain(std::iter::once(end))
        .map(move |time| {
            let time = rounded_time(time);
            if scan && time >= previous {
                while center < reference.len() && reference[center] < time {
                    center += 1;
                }
            } else {
                center = lower_bound(reference, time);
            }
            previous = time;
            center
        })
}

pub fn cue_centers_for_parity(
    reference: String,
    target: String,
    end: i64,
) -> Result<Vec<i64>, String> {
    let reference: Vec<i64> = reference
        .split(',')
        .filter_map(|s| s.parse().ok())
        .collect();
    let target: Vec<f64> = target
        .split(',')
        .filter_map(|s| s.parse::<i64>().ok())
        .map(|value| value as f64 / 2.0)
        .collect();
    Ok(centers(&reference, &target, end as f64)
        .map(|i| i as i64)
        .collect())
}

fn read_doubles(env: &JNIEnv<'_>, array: &JDoubleArray<'_>) -> Option<Vec<f64>> {
    let mut values = vec![0.0; env.get_array_length(array).ok()? as usize];
    env.get_double_array_region(array, 0, &mut values).ok()?;
    Some(values)
}

fn native_centers<'local>(
    env: &JNIEnv<'local>,
    reference: &JDoubleArray<'local>,
    target: &JDoubleArray<'local>,
    end: f64,
) -> Option<JIntArray<'local>> {
    // A cue start originally held as Long is exact below 2^53. If it was
    // outside that range, Kotlin still has the original integer timestamps.
    const EXACT_LIMIT: f64 = (1_u64 << f64::MANTISSA_DIGITS) as f64;
    let reference = read_doubles(env, reference)?;
    if !reference.iter().all(|value| value.abs() < EXACT_LIMIT) {
        return None;
    }
    let reference: Vec<i64> = reference.into_iter().map(|time| time as i64).collect();
    let target = read_doubles(env, target)?;
    if end.is_nan() || target.iter().any(|time| time.is_nan()) {
        return None;
    }
    let result_len = i32::try_from(target.len().checked_add(1)?).ok()?;
    let result: Vec<i32> = centers(&reference, &target, end)
        .map(|i| i as i32)
        .collect();
    let array = env.new_int_array(result_len).ok()?;
    env.set_int_array_region(&array, 0, &result).ok()?;
    Some(array)
}

// SAFETY: The unique JNI symbol matches DesktopCueMatchCenters.buildNative and
// the local array handles are used only on the calling thread.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopCueMatchCenters_buildNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    reference: JDoubleArray<'local>,
    target: JDoubleArray<'local>,
    end: f64,
) -> jintArray {
    native_centers(&env, &reference, &target, end).map_or(std::ptr::null_mut(), JIntArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::{centers, rounded_time};

    #[test]
    fn preserves_duplicate_starts_and_backwards_queries() {
        let values: Vec<_> = centers(&[10, 15, 15, 20], &[15.0, 15.5, 7.0, 25.0], 20.0).collect();
        assert_eq!(values, [1, 3, 0, 4, 3]);
    }

    #[test]
    fn keeps_the_original_binary_search_with_unsorted_input() {
        let values: Vec<_> = centers(&[0, 20, 10, 30], &[15.0, 5.0], 31.0).collect();
        assert_eq!(values, [3, 1, 4]);
    }

    #[test]
    fn rounds_like_kotlin_at_boundaries() {
        assert_eq!(rounded_time(0.5_f64.next_down()), 0);
        assert_eq!(rounded_time(0.5), 1);
        assert_eq!(rounded_time(-0.5), 0);
        assert_eq!(rounded_time(f64::INFINITY), i64::MAX);
        assert_eq!(rounded_time(f64::NEG_INFINITY), 0);
    }
}

use jni::JNIEnv;
use jni::objects::{JClass, JLongArray};
use jni::sys::jlongArray;

const RADIUS: usize = 3;
const WINDOW: usize = RADIUS * 2 + 1;
const MAX_DEVIATION: i64 = 250;

pub fn filtered_shifts(shifts: &[i64]) -> impl Iterator<Item = i64> {
    let mut window = [0; WINDOW];
    shifts
        .iter()
        .copied()
        .enumerate()
        .map(move |(index, shift)| {
            if shifts.len() < WINDOW {
                return shift;
            }
            let first = index.saturating_sub(RADIUS);
            let end = shifts.len().min(index + RADIUS + 1);
            let window = &mut window[..end - first];
            window.copy_from_slice(&shifts[first..end]);
            let (_, median, _) = window.select_nth_unstable(window.len() / 2);
            // Kotlin Long subtraction and abs both wrap at the signed boundary.
            if shift.wrapping_sub(*median).wrapping_abs() <= MAX_DEVIATION {
                shift
            } else {
                *median
            }
        })
}

pub fn local_shifts_for_parity(raw: String) -> Result<Vec<String>, String> {
    let shifts: Vec<i64> = raw
        .split(',')
        .filter_map(|part| part.parse().ok())
        .collect();
    Ok(filtered_shifts(&shifts)
        .map(|step| step.to_string())
        .collect())
}

fn filter_native<'local>(
    env: &JNIEnv<'local>,
    array: &JLongArray<'local>,
) -> Option<JLongArray<'local>> {
    let len = env.get_array_length(array).ok()?;
    let mut shifts = vec![0; len as usize];
    env.get_long_array_region(array, 0, &mut shifts).ok()?;
    let result: Vec<_> = filtered_shifts(&shifts).collect();
    let output = env.new_long_array(len).ok()?;
    env.set_long_array_region(&output, 0, &result).ok()?;
    Some(output)
}

// SAFETY: This unique JNI symbol matches DesktopLocalShiftFilter.filterNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopLocalShiftFilter_filterNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    shifts: JLongArray<'local>,
) -> jlongArray {
    filter_native(&env, &shifts).map_or(std::ptr::null_mut(), JLongArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::filtered_shifts;

    #[test]
    fn corrects_only_shifts_beyond_the_threshold() {
        for (shift, expected) in [
            (250, 250),
            (-250, -250),
            (251, 0),
            (-251, 0),
            (i64::MIN, i64::MIN),
        ] {
            assert_eq!(
                filtered_shifts(&[0, 0, 0, shift, 0, 0, 0]).nth(3),
                Some(expected)
            );
        }
    }

    #[test]
    fn uses_the_upper_median_at_edges() {
        let shifts = [0, 0, 1000, 1000, 0, 0, 0];
        let result: Vec<_> = filtered_shifts(&shifts).collect();
        assert_eq!(result, [1000, 0, 0, 0, 0, 0, 0]);
    }
}

use autosync_coarse::port::{Timeline, active_segment, fixture, read_timeline, segment_score};
use jni::JNIEnv;
use jni::objects::{JClass, JLongArray, JObject};

fn agreement<E>(
    reference: &Timeline,
    target: &Timeline,
    offset: i32,
    precision_only: bool,
    mut check: impl FnMut() -> Result<(), E>,
) -> Result<(i32, i32), E> {
    let mut available = 0;
    let mut passed = 0;
    for segment in 0..3 {
        check()?;
        let Some((first, last)) = active_segment(target, segment) else {
            continue;
        };
        if precision_only {
            if let Some(score) = segment_score(reference, target, offset, first, last, true) {
                available += 1;
                passed += i32::from(score >= 0.68);
            }
            continue;
        }
        let mut strongest = f64::NEG_INFINITY;
        let mut near = f64::NEG_INFINITY;
        for delta in -10_i32..=10 {
            if let Some(score) =
                segment_score(reference, target, offset + delta, first, last, false)
            {
                strongest = strongest.max(score);
                if delta.abs() <= 5 {
                    near = near.max(score);
                }
            }
        }
        if strongest != f64::NEG_INFINITY {
            available += 1;
            passed += i32::from(strongest >= 0.68 && near >= strongest - 0.005);
        }
    }
    Ok((available, passed))
}

pub fn delay_segments_for_parity(
    reference: String,
    target: String,
    offset: i64,
    precision_only: bool,
) -> Result<Vec<i64>, String> {
    if !(-1_000_000..=1_000_000).contains(&offset) {
        return Ok(Vec::new());
    }
    let (Some(reference), Some(target)) = (fixture(&reference), fixture(&target)) else {
        return Ok(Vec::new());
    };
    let (available, passed) =
        agreement(&reference, &target, offset as i32, precision_only, || {
            Ok::<(), String>(())
        })?;
    Ok(vec![i64::from(available), i64::from(passed)])
}

// SAFETY: JNI resolves this unique symbol to DesktopDelaySegmentValidation.validateNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopDelaySegmentValidation_validateNative<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    reference: JLongArray<'local>,
    reference_bins: i32,
    target: JLongArray<'local>,
    target_bins: i32,
    offset: i32,
    precision_only: jni::sys::jboolean,
    cancellation: JObject<'local>,
) -> i32 {
    if !(-999_990..=999_990).contains(&offset) {
        return -1;
    }
    let (Some(reference), Some(target)) = (
        read_timeline(&env, &reference, reference_bins),
        read_timeline(&env, &target, target_bins),
    ) else {
        return -1;
    };
    agreement(&reference, &target, offset, precision_only != 0, || {
        if cancellation.is_null() {
            Ok(())
        } else {
            env.call_method(&cancellation, "invoke", "()Ljava/lang/Object;", &[])
                .map(|_| ())
        }
    })
    .map_or(-1, |(available, passed)| available * 4 + passed)
}

#[cfg(test)]
mod tests {
    use super::delay_segments_for_parity;

    #[test]
    fn an_exact_shift_passes_all_thirds() {
        let target = "11010100011".repeat(13);
        let reference = format!("0000000{target}");
        assert_eq!(
            delay_segments_for_parity(reference, target, 7, false),
            Ok(vec![3, 3])
        );
    }

    #[test]
    fn an_empty_reference_has_zero_precision_for_active_segments() {
        assert_eq!(
            delay_segments_for_parity(String::new(), "111111".to_owned(), 0, true),
            Ok(vec![3, 0])
        );
        assert_eq!(
            delay_segments_for_parity(String::new(), "111111".to_owned(), 0, false),
            Ok(vec![0, 0])
        );
    }
}

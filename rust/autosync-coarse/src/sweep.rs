use super::{Timeline, checked_range, read_timeline, score};
use jni::{
    JNIEnv,
    objects::{JClass, JDoubleArray, JLongArray, JObject},
    signature::ReturnType,
    sys::jdoubleArray,
};
use std::ops::Range;

pub(super) const MAX_SWEEP: i32 = 131_072;
const CHECK_INTERVAL: usize = 64;

pub(super) fn score_sweep(
    reference: &Timeline,
    target: &Timeline,
    offsets: Range<i32>,
    mut check: impl FnMut() -> Option<()>,
) -> Option<Vec<f64>> {
    let mut scores = Vec::with_capacity(offsets.len());
    for (index, offset) in offsets.enumerate() {
        if index % CHECK_INTERVAL == 0 {
            check()?;
        }
        scores.push(score(reference, target, offset).unwrap_or(f64::NAN));
    }
    Some(scores)
}

#[expect(unsafe_code, reason = "JNI export and cached callback method ID")]
// SAFETY: the symbol matches the JVM declaration and is unique.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopCoarseActivityScores_sweepNative<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    reference: JLongArray<'local>,
    reference_bins: i32,
    target: JLongArray<'local>,
    target_bins: i32,
    first: i32,
    count: i32,
    cancellation: JObject<'local>,
) -> jdoubleArray {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        if reference_bins > 58_000 || target_bins > 58_000 {
            return None;
        }
        let offsets = checked_range(i64::from(first), i64::from(count), MAX_SWEEP)?;
        let reference = read_timeline(&env, &reference, reference_bins)?;
        let target = read_timeline(&env, &target, target_bins)?;
        let invoke = if cancellation.is_null() {
            None
        } else {
            let class = env.get_object_class(&cancellation).ok()?;
            Some(
                env.get_method_id(class, "invoke", "()Ljava/lang/Object;")
                    .ok()?,
            )
        };
        let values = score_sweep(&reference, &target, offsets, || {
            if let Some(method) = invoke {
                // SAFETY: method comes from this object's class and has no arguments
                // and the Object return type of Kotlin Function0.invoke.
                let response = unsafe {
                    env.call_method_unchecked(&cancellation, method, ReturnType::Object, &[])
                }
                .ok()?
                .l()
                .ok()?;
                env.delete_local_ref(response).ok()?;
            }
            Some(())
        })?;
        let output = env.new_double_array(count).ok()?;
        env.set_double_array_region(&output, 0, &values).ok()?;
        Some(JDoubleArray::into_raw(output))
    }))
    .ok()
    .flatten()
    .unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::{CHECK_INTERVAL, score_sweep};
    use crate::port::fixture;

    #[test]
    fn checks_cancellation_before_each_block() {
        let timeline = fixture("1010101").unwrap();
        let mut checks = 0;
        let result = score_sweep(&timeline, &timeline, -700..700, || {
            checks += 1;
            (checks < 3).then_some(())
        });
        assert!(result.is_none());
        assert_eq!(checks, 3);
        let result = score_sweep(&timeline, &timeline, 0..(CHECK_INTERVAL as i32 + 3), || {
            Some(())
        })
        .unwrap();
        assert_eq!(result.len(), CHECK_INTERVAL + 3);
        assert_eq!(result[0], 1.0);
        assert!(result[CHECK_INTERVAL].is_nan());
    }
}

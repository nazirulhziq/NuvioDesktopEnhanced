#![deny(unsafe_code)]

use autosync_coarse::port::{Timeline, fixture, read_timeline, score};
use jni::{
    JNIEnv,
    objects::{JClass, JLongArray, JObject, JValue},
    sys::jobject,
};

const MAX_START: i64 = 28_800_000;
const TOLERANCE: i64 = 250;

struct Search<'a> {
    reference: &'a Timeline,
    target: &'a Timeline,
    reference_starts: &'a [i64],
    target_starts: &'a [i64],
    scale: f64,
    first: i32,
    count: usize,
}

fn agreement(reference: &[i64], target: &[i64], offset: i64) -> f64 {
    let mut sum = 0.0;
    let mut cursor = 0;
    for start in target {
        let mapped = start + offset;
        while cursor < reference.len() && reference[cursor] < mapped - TOLERANCE {
            cursor += 1;
        }
        if cursor == reference.len() {
            break;
        }
        let mut nearest = i64::MAX;
        for &candidate in &reference[cursor..] {
            if candidate > mapped + TOLERANCE {
                break;
            }
            nearest = nearest.min((candidate - mapped).abs());
        }
        if nearest <= TOLERANCE {
            sum += (TOLERANCE - nearest) as f64 / TOLERANCE as f64;
        }
    }
    sum
}

fn select(search: Search, mut cancel: impl FnMut() -> Option<()>) -> Option<(i32, f64)> {
    if !(0.94..=1.06).contains(&search.scale)
        || !(1..=128).contains(&search.count)
        || !(-1_000_000..=1_000_000).contains(&search.first)
        || search
            .reference_starts
            .iter()
            .chain(search.target_starts)
            .any(|start| !(0..=MAX_START).contains(start))
    {
        return None;
    }
    let mut scores = [f64::NAN; 128];
    let mut best = None::<(usize, f64)>;
    for (index, entry) in scores[..search.count].iter_mut().enumerate() {
        if index.is_multiple_of(8) {
            cancel()?;
        }
        let Some(value) = score(search.reference, search.target, search.first + index as i32)
        else {
            continue;
        };
        *entry = value;
        if best.is_none_or(|(_, old)| value > old) {
            best = Some((index, value));
        }
    }
    let (mut chosen, best_score) = best?;
    // The scale is identical for every candidate. Round the scaled start once.
    let mapped: Vec<i64> = search
        .target_starts
        .iter()
        .map(|&start| {
            let ms = start as f64 * search.scale;
            let floor = ms.floor();
            floor as i64 + i64::from(ms - floor >= 0.5)
        })
        .collect();
    let mut chosen_agreement = -1.0;
    for (index, &value) in scores[..search.count].iter().enumerate() {
        if index.is_multiple_of(8) {
            cancel()?;
        }
        if value.is_nan() || value < best_score - 0.005 {
            continue;
        }
        let offset = i64::from(search.first + index as i32) * 100;
        let onsets = agreement(search.reference_starts, &mapped, offset);
        if onsets > chosen_agreement || (onsets == chosen_agreement && value > scores[chosen]) {
            chosen = index;
            chosen_agreement = onsets;
        }
    }
    cancel()?;
    Some((search.first + chosen as i32, scores[chosen]))
}

fn parse_starts(value: &str) -> Option<Vec<i64>> {
    if value.is_empty() {
        return Some(Vec::new());
    }
    value.split(',').map(|item| item.parse().ok()).collect()
}

pub fn fine_offset_for_parity(
    reference: String,
    target: String,
    reference_starts: String,
    target_starts: String,
    scale: f64,
    first: i64,
    count: i64,
) -> Result<Vec<String>, String> {
    if reference.encode_utf16().count() > 4096 || target.encode_utf16().count() > 4096 {
        return Ok(Vec::new());
    }
    let found = (|| {
        select(
            Search {
                reference: &fixture(&reference)?,
                target: &fixture(&target)?,
                reference_starts: &parse_starts(&reference_starts)?,
                target_starts: &parse_starts(&target_starts)?,
                scale,
                first: first as i32,
                count: (count as i32) as usize,
            },
            || Some(()),
        )
    })();
    Ok(found.map_or_else(Vec::new, |(bin, score)| {
        vec![bin.to_string(), (score.to_bits() as i64).to_string()]
    }))
}

fn starts(env: &JNIEnv, values: &JLongArray) -> Option<Vec<i64>> {
    let count = env.get_array_length(values).ok()? as usize;
    if count > 32_000 {
        return None;
    }
    let mut output = vec![0; count];
    env.get_long_array_region(values, 0, &mut output).ok()?;
    Some(output)
}

#[expect(
    unsafe_code,
    reason = "The JVM resolves this exact native method symbol"
)]
// SAFETY: This is the unique JNI name and matches the JVM static native declaration.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopFineActivitySearch_selectNative<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    reference: JLongArray<'local>,
    reference_bins: i32,
    target: JLongArray<'local>,
    target_bins: i32,
    reference_starts: JLongArray<'local>,
    target_starts: JLongArray<'local>,
    scale: f64,
    first: i32,
    count: i32,
    cancellation: JObject<'local>,
) -> jobject {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let reference = read_timeline(&env, &reference, reference_bins)?;
        let target = read_timeline(&env, &target, target_bins)?;
        let reference_starts = starts(&env, &reference_starts)?;
        let target_starts = starts(&env, &target_starts)?;
        let (bin, score) = select(
            Search {
                reference: &reference,
                target: &target,
                reference_starts: &reference_starts,
                target_starts: &target_starts,
                scale,
                first,
                count: count as usize,
            },
            || {
                if !cancellation.is_null() {
                    let response = env
                        .call_method(&cancellation, "invoke", "()Ljava/lang/Object;", &[])
                        .ok()?
                        .l()
                        .ok()?;
                    env.delete_local_ref(response).ok()?;
                }
                Some(())
            },
        )?;
        env.new_object(
            "com/nuvio/app/features/autosync/FineOffset",
            "(ID)V",
            &[JValue::Int(bin), JValue::Double(score)],
        )
        .ok()
        .map(JObject::into_raw)
    }))
    .ok()
    .flatten()
    .unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn picks_the_best_cue_start_when_activity_scores_tie() {
        let values = fine_offset_for_parity(
            "1".repeat(14),
            "111".into(),
            "700".into(),
            "0".into(),
            1.0,
            0,
            10,
        )
        .unwrap();
        assert_eq!(values, ["7", "4607182418800017408"]);
    }

    #[test]
    fn returns_no_candidate_for_non_overlapping_activity() {
        let values =
            fine_offset_for_parity("11".into(), "11".into(), "0".into(), "0".into(), 1.0, 8, 4)
                .unwrap();
        assert!(values.is_empty());
    }
}

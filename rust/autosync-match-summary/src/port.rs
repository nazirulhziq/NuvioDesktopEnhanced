use autosync_structural_coverage::port::StructuralCoverage;
use jni::JNIEnv;
use jni::objects::{JClass, JDoubleArray, JLongArray};
use jni::sys::jdoubleArray;

const GROUP_FIELDS: usize = 5;
const PARITY_FIELDS: usize = 11;
const SUMMARY_FIELDS: usize = PARITY_FIELDS + 1;

fn summarize(
    reference: &[f64],
    target: &[f64],
    groups: &[i64],
    coverage_enabled: bool,
) -> Option<[f64; SUMMARY_FIELDS]> {
    let (groups, trailing) = groups.as_chunks::<GROUP_FIELDS>();
    if groups.is_empty() || !trailing.is_empty() {
        return None;
    }
    let mut matched_reference = 0;
    let mut matched_target = 0;
    let mut reference_end = 0;
    let mut target_end = 0;
    let mut longest_target_skip = 0;
    let mut total_cost = 0.0;
    let mut shape_counts = [0; 6];
    let mut residuals = Vec::with_capacity(groups.len());
    let mut coverage = if coverage_enabled {
        StructuralCoverage::new(target.len())
    } else {
        None
    };

    for group in groups {
        let shape = match (group[1], group[3]) {
            (1, 1) => 0,
            (1, 2) => 1,
            (2, 1) => 2,
            (1, 3) => 3,
            (3, 1) => 4,
            (2, 2) => 5,
            _ => return None,
        };
        let r = usize::try_from(group[0]).ok()?;
        let t = usize::try_from(group[2]).ok()?;
        let nr = group[1] as usize;
        let nt = group[3] as usize;
        if r < reference_end || t < target_end || r >= reference.len() || t >= target.len() {
            return None;
        }
        let next_reference = r.checked_add(nr)?;
        let next_target = t.checked_add(nt)?;
        if next_reference > reference.len() || next_target > target.len() {
            return None;
        }
        longest_target_skip = longest_target_skip.max(t - target_end);
        matched_reference += nr;
        matched_target += nt;
        reference_end = next_reference;
        target_end = next_target;
        let cost = f64::from_bits(group[4] as u64);
        total_cost += cost;
        if let Some(coverage) = &mut coverage {
            coverage.add(t, nt, cost)?;
        }
        shape_counts[shape] += 1;
        residuals.push((reference[r] - target[t]).abs());
    }
    longest_target_skip = longest_target_skip.max(target.len() - target_end);
    let count = residuals.len();
    let (_, median, _) = residuals.select_nth_unstable_by(count / 2, f64::total_cmp);
    Some([
        matched_target as f64,
        matched_reference as f64,
        longest_target_skip as f64,
        total_cost / count as f64,
        *median,
        f64::from(shape_counts[0]),
        f64::from(shape_counts[1]),
        f64::from(shape_counts[2]),
        f64::from(shape_counts[3]),
        f64::from(shape_counts[4]),
        f64::from(shape_counts[5]),
        f64::from(coverage.as_ref().map_or(-1, StructuralCoverage::passed)),
    ])
}

pub fn cue_match_summary_for_parity(
    reference: String,
    target: String,
    raw_groups: String,
) -> Result<Vec<f64>, String> {
    let times = |raw: String| {
        raw.split(',')
            .filter_map(|part| part.parse::<i64>().ok())
            .map(|time| time as f64)
            .collect::<Vec<_>>()
    };
    let mut groups = Vec::new();
    for entry in raw_groups.split(';') {
        let fields: Vec<i32> = entry
            .split(',')
            .filter_map(|part| part.parse().ok())
            .collect();
        let [r, nr, t, nt, cost] = fields[..] else {
            return Ok(Vec::new());
        };
        groups.extend([
            i64::from(r),
            i64::from(nr),
            i64::from(t),
            i64::from(nt),
            (f64::from(cost) / 10.0).to_bits() as i64,
        ]);
    }
    Ok(summarize(&times(reference), &times(target), &groups, false)
        .map_or_else(Vec::new, |v| v[..PARITY_FIELDS].to_vec()))
}

fn read_times(env: &JNIEnv<'_>, array: &JDoubleArray<'_>) -> Option<Vec<f64>> {
    let mut values = vec![0.0; env.get_array_length(array).ok()? as usize];
    env.get_double_array_region(array, 0, &mut values).ok()?;
    Some(values)
}

fn native_summary<'local>(
    env: &JNIEnv<'local>,
    reference: &JDoubleArray<'local>,
    target: &JDoubleArray<'local>,
    groups: &JLongArray<'local>,
    coverage: bool,
) -> Option<JDoubleArray<'local>> {
    let reference = read_times(env, reference)?;
    let target = read_times(env, target)?;
    let mut wire = vec![0; env.get_array_length(groups).ok()? as usize];
    env.get_long_array_region(groups, 0, &mut wire).ok()?;
    let result = summarize(&reference, &target, &wire, coverage)?;
    let array = env.new_double_array(SUMMARY_FIELDS as i32).ok()?;
    env.set_double_array_region(&array, 0, &result).ok()?;
    Some(array)
}

// SAFETY: The unique JNI symbol matches DesktopCueMatchSummary.summarizeWithCoverageNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopCueMatchSummary_summarizeWithCoverageNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    reference: JDoubleArray<'local>,
    target: JDoubleArray<'local>,
    groups: JLongArray<'local>,
    coverage: jni::sys::jboolean,
) -> jdoubleArray {
    native_summary(&env, &reference, &target, &groups, coverage != 0)
        .map_or(std::ptr::null_mut(), JDoubleArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::summarize;

    #[test]
    fn computes_skip_run_median_and_shape_counts() {
        let reference = [0.0, 20.0, 40.0];
        let target = [0.0, 12.0, 26.0, 32.0, 49.0, 53.0, 64.0, 80.0];
        let groups = [
            0,
            1,
            1,
            2,
            1.0_f64.to_bits() as i64,
            2,
            1,
            4,
            1,
            5.0_f64.to_bits() as i64,
        ];
        assert_eq!(
            summarize(&reference, &target, &groups, true),
            Some([3.0, 2.0, 3.0, 3.0, 12.0, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0])
        );
    }

    #[test]
    fn leaves_invalid_or_overlapping_groups_to_the_caller() {
        assert!(summarize(&[0.0], &[0.0], &[0, 1, 0, 1], false).is_none());
        assert!(summarize(&[0.0], &[0.0], &[0, 2, 0, 1, 0], false).is_none());
        assert!(summarize(&[0.0], &[0.0], &[0, 1, 0, 1, 0, 0, 1, 0, 1, 0], false).is_none());
    }
}

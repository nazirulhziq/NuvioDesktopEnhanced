use jni::JNIEnv;
use jni::objects::{JClass, JLongArray};
use jni::sys::jlongArray;

const TOLERANCE: i64 = 1_250;
const DISTINCT: i64 = 3_000;
const MAX_SEEDS: usize = 12;
const MAX_CUES: usize = 32_000;

struct Candidate {
    offset: i64,
    matches: usize,
    score: f64,
    segments: u32,
}

fn matched_pairs(reference: &[i64], target: &[i64], offset: i64) -> Vec<(i64, i64)> {
    let mut matches = Vec::with_capacity(reference.len().min(target.len()));
    let mut next_available = 0;
    for &r in reference {
        let expected = r.wrapping_sub(offset);
        let first = target
            .partition_point(|&t| t < expected.wrapping_sub(TOLERANCE))
            .max(next_available);
        let mut best_residual = i64::MAX;
        let mut closest = None;
        for (index, &t) in target.iter().enumerate().skip(first) {
            if t > expected.wrapping_add(TOLERANCE) {
                break;
            }
            let residual = t.wrapping_add(offset).wrapping_sub(r).wrapping_abs();
            if residual < best_residual {
                best_residual = residual;
                closest = Some((index, t));
            }
        }
        if let Some((index, t)) = closest {
            matches.push((r, t));
            next_available = index + 1;
        }
    }
    matches
}

fn evaluate(reference: &[i64], target: &[i64], seed: i64) -> Candidate {
    let initial = matched_pairs(reference, target, seed);
    if initial.is_empty() {
        return Candidate {
            offset: seed,
            matches: 0,
            score: 0.0,
            segments: 0,
        };
    }
    let mut shifts: Vec<_> = initial.iter().map(|&(r, t)| r.wrapping_sub(t)).collect();
    let middle = shifts.len() / 2;
    let (_, offset, _) = shifts.select_nth_unstable(middle);
    let offset = *offset;
    let matches = matched_pairs(reference, target, offset);
    let first = reference[0];
    let span = reference[reference.len() - 1].wrapping_sub(first).max(1);
    let covered = matches.iter().fold(0u8, |bits, &(r, _)| {
        let segment = r
            .wrapping_sub(first)
            .wrapping_mul(3)
            .wrapping_div(span.wrapping_add(1)) as i32;
        bits | (1 << segment.clamp(0, 2))
    });
    Candidate {
        offset,
        matches: matches.len(),
        score: matches.len() as f64 / reference.len() as f64,
        segments: covered.count_ones(),
    }
}

fn select(reference: &[i64], target: &[i64], seeds: &[i64]) -> Option<[i64; 5]> {
    if reference.is_empty() {
        return None;
    }
    let mut candidates: Vec<_> = seeds
        .iter()
        .map(|&seed| evaluate(reference, target, seed))
        .collect();
    candidates.sort_by(|left, right| right.score.total_cmp(&left.score));
    let best = candidates.first()?;
    let second = candidates
        .iter()
        .find(|candidate| candidate.offset.wrapping_sub(best.offset).wrapping_abs() >= DISTINCT);
    let margin = best.score - second.map_or(0.0, |candidate| candidate.score);
    Some([
        best.offset,
        best.matches as i64,
        best.score.to_bits() as i64,
        i64::from(best.segments),
        margin.to_bits() as i64,
    ])
}

pub fn sampled_candidates_for_parity(
    reference: String,
    target: String,
    seeds: String,
) -> Result<Vec<String>, String> {
    let parse = |text: String| {
        text.split(',')
            .filter_map(|part| part.parse::<i64>().ok())
            .collect::<Vec<_>>()
    };
    let mut reference = parse(reference);
    let mut target = parse(target);
    reference.sort_unstable();
    target.sort_unstable();
    let seeds = parse(seeds);
    Ok(
        select(&reference, &target, &seeds[..seeds.len().min(MAX_SEEDS)])
            .map_or_else(Vec::new, |values| {
                values.iter().map(ToString::to_string).collect()
            }),
    )
}

fn read(env: &JNIEnv<'_>, array: &JLongArray<'_>, limit: usize) -> Option<Vec<i64>> {
    let size = env.get_array_length(array).ok()? as usize;
    if size > limit {
        return None;
    }
    let mut values = vec![0; size];
    env.get_long_array_region(array, 0, &mut values).ok()?;
    Some(values)
}

fn select_native<'local>(
    env: &JNIEnv<'local>,
    reference: &JLongArray<'local>,
    target: &JLongArray<'local>,
    seeds: &JLongArray<'local>,
) -> Option<JLongArray<'local>> {
    let result = select(
        &read(env, reference, MAX_CUES)?,
        &read(env, target, MAX_CUES)?,
        &read(env, seeds, MAX_SEEDS)?,
    )?;
    let wire = env.new_long_array(result.len() as i32).ok()?;
    env.set_long_array_region(&wire, 0, &result).ok()?;
    Some(wire)
}

// SAFETY: This unique JNI symbol matches DesktopSampledCandidates.selectNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopSampledCandidates_selectNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    reference: JLongArray<'local>,
    target: JLongArray<'local>,
    seeds: JLongArray<'local>,
) -> jlongArray {
    select_native(&env, &reference, &target, &seeds)
        .map_or(std::ptr::null_mut(), JLongArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::{matched_pairs, select};

    #[test]
    fn preserves_earlier_equal_distance_match_and_consumes_each_target_once() {
        assert_eq!(
            matched_pairs(&[1000, 1000, 1000], &[999, 1001], 0),
            [(1000, 999), (1000, 1001)]
        );
    }
    #[test]
    fn returns_refined_delay_and_whole_timeline_coverage() {
        let result = select(&[1500, 5500, 9500, 13500], &[0, 4000, 8000, 12000], &[1400]).unwrap();
        assert_eq!([result[0], result[1], result[3]], [1500, 4, 3]);
        assert_eq!(f64::from_bits(result[4] as u64), 1.0);
    }
}

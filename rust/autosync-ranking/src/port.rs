#![deny(unsafe_code)]

use jni::{
    JNIEnv,
    objects::{JClass, JDoubleArray, JIntArray, JObject, JObjectArray, JValue},
    sys::jobject,
};

const BIN_MS: i64 = 500;
const DISTINCT_MS: f64 = 3_000.0;
const MAX_SWEEPS: usize = 16;
const MAX_SCORES: usize = 60_000;

struct Sweep {
    scale: f64,
    first: i32,
    scores: Vec<f64>,
}

impl Sweep {
    fn offset(&self, index: usize) -> i64 {
        (i64::from(self.first) + index as i64) * BIN_MS
    }
}

struct Selection {
    offset: i64,
    scale: f64,
    score: f64,
    margin: f64,
    left: i64,
    right: i64,
}

fn select(sweeps: &[Sweep], target_end: f64) -> Option<Selection> {
    let mut winning = None;
    let mut best = f64::NEG_INFINITY;
    for sweep in sweeps {
        for (index, score) in sweep.scores.iter().copied().enumerate() {
            if score > best {
                winning = Some((sweep, index));
                best = score;
            }
        }
    }
    let (winner, best_index) = winning?;
    let best_offset = winner.offset(best_index);
    let best_end = target_end * winner.scale + best_offset as f64;
    let mut second = f64::NEG_INFINITY;
    for sweep in sweeps {
        for (index, score) in sweep.scores.iter().copied().enumerate() {
            if score.is_nan() || score <= second {
                continue;
            }
            let offset = sweep.offset(index);
            let start_delta = (best_offset - offset).abs() as f64;
            let end_delta = (best_end - (target_end * sweep.scale + offset as f64)).abs();
            if start_delta.max(end_delta) >= DISTINCT_MS {
                second = score;
            }
        }
    }

    let edge = |direction: isize| {
        let mut index = best_index;
        for distance in 1..=6 {
            let Some(next) = best_index.checked_add_signed(direction * distance) else {
                break;
            };
            let Some(&score) = winner.scores.get(next) else {
                break;
            };
            if score.is_nan() || score < best - 0.01 {
                break;
            }
            index = next;
        }
        winner.offset(index)
    };
    let margin = best
        - if second == f64::NEG_INFINITY {
            0.0
        } else {
            second
        };
    Some(Selection {
        offset: best_offset,
        scale: winner.scale,
        score: best,
        margin,
        left: edge(-1),
        right: edge(1),
    })
}

fn sweep(scale: f64, first: i32, scores: Vec<f64>) -> Option<Sweep> {
    if !(0.94..=1.06).contains(&scale)
        || !(-1_000_000..=1_000_000).contains(&first)
        || scores.len() > MAX_SCORES
        || scores
            .iter()
            .any(|s| !s.is_nan() && !(0.0..=1.0).contains(s))
    {
        return None;
    }
    Some(Sweep {
        scale,
        first,
        scores,
    })
}

pub fn coarse_transform_for_parity(input: String, end_text: String) -> Result<Vec<String>, String> {
    let Ok(end) = end_text.trim().parse::<f64>() else {
        return Ok(Vec::new());
    };
    if !end.is_finite() || input.split(';').count() > MAX_SWEEPS {
        return Ok(Vec::new());
    }
    let sweeps: Option<Vec<_>> = input
        .split(';')
        .map(|part| {
            let mut fields = part.splitn(3, ':');
            let scale = fields.next()?.trim().parse().ok()?;
            let first = fields.next()?.parse().ok()?;
            let scores = fields
                .next()?
                .split(',')
                .map(|token| {
                    if token == "-" {
                        Some(f64::NAN)
                    } else {
                        token
                            .trim()
                            .parse::<f64>()
                            .ok()
                            .filter(|n| (0.0..=1.0).contains(n))
                    }
                })
                .collect::<Option<Vec<f64>>>()?;
            sweep(scale, first, scores)
        })
        .collect();
    let Some(selected) = sweeps.and_then(|values| select(&values, end)) else {
        return Ok(Vec::new());
    };
    Ok([
        selected.offset,
        selected.scale.to_bits() as i64,
        selected.score.to_bits() as i64,
        selected.margin.to_bits() as i64,
        selected.left,
        selected.right,
    ]
    .map(|n| n.to_string())
    .into())
}

#[expect(
    unsafe_code,
    reason = "The JVM resolves this exact native method symbol"
)]
// SAFETY: This is the unique JNI name and matches the JVM static native declaration.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopCoarseRanking_selectNative<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    scales: JDoubleArray<'local>,
    starts: JIntArray<'local>,
    scores: JObjectArray<'local>,
    target_end: f64,
) -> jobject {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let count = env.get_array_length(&scales).ok()? as usize;
        if !target_end.is_finite()
            || !(1..=MAX_SWEEPS).contains(&count)
            || env.get_array_length(&starts).ok()? as usize != count
            || env.get_array_length(&scores).ok()? as usize != count
        {
            return None;
        }
        let mut scale = [0.0; MAX_SWEEPS];
        let mut start = [0; MAX_SWEEPS];
        env.get_double_array_region(&scales, 0, &mut scale[..count])
            .ok()?;
        env.get_int_array_region(&starts, 0, &mut start[..count])
            .ok()?;
        let mut sweeps = Vec::with_capacity(count);
        for index in 0..count {
            let array =
                JDoubleArray::from(env.get_object_array_element(&scores, index as i32).ok()?);
            let len = env.get_array_length(&array).ok()? as usize;
            if len > MAX_SCORES {
                return None;
            }
            let mut values = vec![0.0; len];
            env.get_double_array_region(&array, 0, &mut values).ok()?;
            sweeps.push(sweep(scale[index], start[index], values)?);
        }
        let winner = select(&sweeps, target_end)?;
        env.new_object(
            "com/nuvio/app/features/autosync/CoarseSelection",
            "(JDDDJJ)V",
            &[
                JValue::Long(winner.offset),
                JValue::Double(winner.scale),
                JValue::Double(winner.score),
                JValue::Double(winner.margin),
                JValue::Long(winner.left),
                JValue::Long(winner.right),
            ],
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
    fn retains_first_best_and_stops_plateau_at_missing_scores() {
        let values = sweep(1.0, -2, vec![0.8, 0.799, f64::NAN, 0.8]).unwrap();
        let result = select(&[values], 0.0).unwrap();
        assert_eq!(
            (result.offset, result.left, result.right),
            (-1000, -1000, -500)
        );
    }

    #[test]
    fn recognizes_distinct_end_times_from_scale_only() {
        let first = sweep(1.0, 0, vec![0.8]).unwrap();
        let second = sweep(0.96, 0, vec![0.75]).unwrap();
        let result = select(&[first, second], 2_000_000.0).unwrap();
        assert_eq!(result.margin, 0.8 - 0.75);
    }
}

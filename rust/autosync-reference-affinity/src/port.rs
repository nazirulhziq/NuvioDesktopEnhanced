use jni::{
    JNIEnv,
    objects::{JClass, JLongArray},
    sys::jlongArray,
};

const MAX_CUES: usize = 100_000;
const FIELDS: usize = 34;

fn sample(cues: &[i64], limit: usize) -> Vec<i64> {
    if cues.len() <= limit {
        return cues.to_vec();
    }
    let mut samples = Vec::with_capacity(limit);
    for index in 0..limit {
        let start = cues[index * (cues.len() - 1) / (limit - 1)];
        if !samples.contains(&start) {
            samples.push(start);
        }
    }
    samples
}

fn round_to_long(value: f64) -> i64 {
    let floor = value.floor();
    (floor + f64::from(value - floor >= 0.5)) as i64
}

fn nearest_distance(reference: &[i64], start: i64) -> i64 {
    let mut low = 0;
    let mut high = reference.len();
    while low < high {
        let middle = (low + high) / 2;
        if reference[middle] < start {
            low = middle + 1;
        } else {
            high = middle;
        }
    }
    let mut distance = reference
        .get(low)
        .map_or(i64::MAX, |value| value.wrapping_sub(start).wrapping_abs());
    if low > 0 {
        distance = distance.min(reference[low - 1].wrapping_sub(start).wrapping_abs());
    }
    distance
}

fn evidence(reference: &[i64], target: &[i64]) -> [i64; FIELDS] {
    let mut result = [0; FIELDS];
    if reference.len() < 4 || target.len() < 4 {
        return result;
    }
    let reference_sample = sample(reference, 24);
    let target_sample = sample(target, 32);
    result[0] = target_sample.len() as i64;
    let mut scales = [
        1.0f64,
        25.0 / 23.976,
        23.976 / 25.0,
        25.0 / 24.0,
        24.0 / 25.0,
        24.0 / 23.976,
        23.976 / 24.0,
        0.0,
    ];
    let mut scale_count = 7;
    let reference_span = reference[reference.len() - 1].wrapping_sub(reference[0]);
    let target_span = target[target.len() - 1].wrapping_sub(target[0]);
    if reference_span > 0 && target_span > 0 {
        let observed = reference_span as f64 / target_span as f64;
        if (0.94..=1.06).contains(&observed)
            && scales[..scale_count]
                .iter()
                .all(|scale| (scale - observed).abs() >= 0.00035)
        {
            scales[scale_count] = observed;
            scale_count += 1;
        }
    }
    let mut projected = [0; 32];
    let projected = &mut projected[..target_sample.len()];
    for scale in &scales[..scale_count] {
        for (output, time) in projected.iter_mut().zip(&target_sample) {
            *output = round_to_long(*time as f64 * scale);
        }
        let mut offsets = [0; 4];
        for anchor in 0..4 {
            let offset = reference_sample[anchor * (reference_sample.len() - 1) / 3]
                .wrapping_sub(projected[anchor * (projected.len() - 1) / 3]);
            if offsets[..anchor].contains(&offset) {
                offsets[anchor] = offset;
                continue;
            }
            offsets[anchor] = offset;
            let mut hits = 0;
            let mut total = 0i64;
            for &time in projected.iter() {
                let distance = nearest_distance(reference, time.wrapping_add(offset));
                if distance <= 1800 {
                    hits += 1;
                    total = total.wrapping_add(distance);
                }
            }
            if hits == 0 {
                continue;
            }
            let bit = 1i64 << hits;
            if result[1] & bit == 0 || total < result[hits + 1] {
                result[hits + 1] = total;
            }
            result[1] |= bit;
        }
    }
    result
}

pub fn reference_affinity_for_parity(
    reference: String,
    target: String,
) -> Result<Vec<i64>, String> {
    let parse = |arg: &str| {
        arg.split(',')
            .filter_map(|item| item.parse::<i64>().ok())
            .collect::<Vec<_>>()
    };
    Ok(evidence(&parse(&reference), &parse(&target)).to_vec())
}

fn read_array(env: &JNIEnv<'_>, array: &JLongArray<'_>) -> Option<Vec<i64>> {
    let size = env.get_array_length(array).ok()? as usize;
    if size > MAX_CUES {
        return None;
    }
    let mut values = vec![0; size];
    env.get_long_array_region(array, 0, &mut values).ok()?;
    Some(values)
}

fn measure<'local>(
    env: &JNIEnv<'local>,
    reference: &JLongArray<'local>,
    target: &JLongArray<'local>,
) -> Option<JLongArray<'local>> {
    let data = evidence(&read_array(env, reference)?, &read_array(env, target)?);
    let output = env.new_long_array(FIELDS as i32).ok()?;
    env.set_long_array_region(&output, 0, &data).ok()?;
    Some(output)
}

// SAFETY: JNI resolves this export to DesktopReferenceAffinity.measureNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopReferenceAffinity_measureNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    reference: JLongArray<'local>,
    target: JLongArray<'local>,
) -> jlongArray {
    measure(&env, &reference, &target).map_or(std::ptr::null_mut(), JLongArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::{evidence, round_to_long};

    #[test]
    fn shifted_reference_keeps_exact_match() {
        let data = evidence(&[100, 3000, 5000, 9000], &[200, 3100, 5100, 9100]);
        assert_eq!(data[0], 4);
        assert_ne!(data[1] & (1 << 4), 0);
        assert_eq!(data[5], 0);
    }

    #[test]
    fn java_style_rounding_keeps_ties_toward_positive_infinity() {
        assert_eq!(round_to_long(-1.5), -1);
        assert_eq!(round_to_long(0.49999999999999994), 0);
        assert_eq!(round_to_long(i64::MAX as f64), i64::MAX);
    }
}

use jni::{
    JNIEnv,
    objects::{JClass, JLongArray},
    sys::{jlong, jlongArray},
};

fn flags(input: &[i64]) -> Option<i64> {
    let &[
        size,
        skipped,
        longest,
        confident,
        delay_only,
        allow_margin,
        segments,
        coverage_bits,
        cost_bits,
        score_bits,
        margin_bits,
        ratio_bits,
    ] = input
    else {
        return None;
    };
    let size = size as i32;
    let skipped = skipped as i32;
    let small = size < 8;
    let needed_score = if small { 0.72 } else { 0.55 };
    let needed_margin = if small { 0.03 } else { 0.02 };
    let needed_segments = if small { 2 } else { 3 };
    let coverage = f64::from_bits(coverage_bits as u64);
    let cost = f64::from_bits(cost_bits as u64);
    let score = f64::from_bits(score_bits as u64);
    let margin = f64::from_bits(margin_bits as u64);
    let simple_ratio = f64::from_bits(ratio_bits as u64);
    let skip_only = confident == 0
        && longest as i32 > 12
        && size.wrapping_sub(skipped) >= size.min(20)
        && coverage >= 0.84
        && cost <= 2.35;
    let margin_ok = margin >= needed_margin || (delay_only != 0 && allow_margin != 0);

    let mut result = 0;
    for (bit, set) in [
        (1, skip_only),
        (2, score < needed_score),
        (4, !margin_ok),
        (8, (segments as i32) < needed_segments),
        (16, coverage < 0.90),
        (32, cost > 1.10),
        (64, simple_ratio < 0.55),
    ] {
        if set {
            result |= bit;
        }
    }
    Some(result)
}

fn shift(values: &[i64], offset: i64) -> Option<Vec<i64>> {
    let (rows, trailing) = values.as_chunks::<2>();
    if !trailing.is_empty() {
        return None;
    }
    Some(
        rows.iter()
            .flat_map(|&[start, end]| {
                let shifted = start.wrapping_add(offset).max(0);
                [
                    shifted,
                    end.wrapping_add(offset).max(shifted.wrapping_add(1)),
                ]
            })
            .collect(),
    )
}

pub fn delay_finalization_for_parity(raw: String, mode: String) -> Result<Vec<i64>, String> {
    let values: Vec<_> = raw
        .split(',')
        .filter_map(|value| value.parse().ok())
        .collect();
    Ok(match mode.as_str() {
        "confidence" => flags(&values).map(|flags| vec![flags]),
        "shift" => values
            .split_first()
            .and_then(|(&offset, cues)| shift(cues, offset)),
        _ => None,
    }
    .unwrap_or_default())
}

fn native<'local>(
    env: &JNIEnv<'local>,
    input: &JLongArray<'local>,
    offset: i64,
) -> Option<JLongArray<'local>> {
    let count = env.get_array_length(input).ok()?;
    if count > 80_000 {
        return None;
    }
    let mut values = vec![0; count as usize];
    env.get_long_array_region(input, 0, &mut values).ok()?;
    let shifted = shift(&values, offset)?;
    let output = env.new_long_array(count).ok()?;
    env.set_long_array_region(&output, 0, &shifted).ok()?;
    Some(output)
}

// SAFETY: JNI resolves this export to DesktopDelayFinalization.shiftNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopDelayFinalization_shiftNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    input: JLongArray<'local>,
    offset: jlong,
) -> jlongArray {
    native(&env, &input, offset).map_or(std::ptr::null_mut(), JLongArray::into_raw)
}

// SAFETY: JNI resolves this export to DesktopDelayFinalization.confidenceNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopDelayFinalization_confidenceNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    input: JLongArray<'local>,
) -> jlong {
    let mut values = [0; 12];
    if env.get_array_length(&input).ok() != Some(12)
        || env.get_long_array_region(&input, 0, &mut values).is_err()
    {
        return -1;
    }
    flags(&values).unwrap_or(-1)
}

#[cfg(test)]
mod tests {
    use super::{flags, shift};

    #[test]
    fn clips_negative_times_but_leaves_unsorted_source_order() {
        assert_eq!(
            shift(&[100, 600, 5, 50, 30, 10], -100),
            Some(vec![0, 500, 0, 1, 0, 1])
        );
        assert_eq!(shift(&[i64::MAX, 0], 0), Some(vec![i64::MAX, 0]));
    }

    #[test]
    fn retains_skip_override_and_activity_margin_as_separate_reasons() {
        let input = [
            30,
            2,
            13,
            0,
            1,
            1,
            3,
            0.92f64.to_bits() as i64,
            0.5f64.to_bits() as i64,
            0.60f64.to_bits() as i64,
            0,
            0.59f64.to_bits() as i64,
        ];
        assert_eq!(flags(&input), Some(1));
        let mut input = input;
        input[5] = 0;
        assert_eq!(flags(&input), Some(5));
    }
}

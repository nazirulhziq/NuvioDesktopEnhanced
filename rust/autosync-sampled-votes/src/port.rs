use jni::{
    JNIEnv,
    objects::{JClass, JLongArray},
    sys::jlongArray,
};

const LIMIT: i64 = 180_000;
const BIN_WIDTH: i64 = 250;
const MAX_BIN: i64 = LIMIT / BIN_WIDTH;
const MAX_CUES: usize = 32_000;

fn votes(reference: &[i64], target: &[i64]) -> Option<Vec<i64>> {
    let mut counts = [0_i64; (MAX_BIN * 2 + 1) as usize];
    let mut order = Vec::new();
    let mut first = 0;
    for &r in reference {
        let minimum = r.checked_sub(LIMIT)?;
        let maximum = r.checked_add(LIMIT)?;
        while first < target.len() && target[first] < minimum {
            first += 1;
        }
        for &t in &target[first..] {
            if t > maximum {
                break;
            }
            // Round small, bounded integer differences towards positive infinity on ties.
            let bin = (r - t + BIN_WIDTH / 2).div_euclid(BIN_WIDTH);
            let index = (bin + MAX_BIN) as usize;
            if counts[index] == 0 {
                order.push(bin);
            }
            counts[index] += 1;
        }
    }
    Some(
        order
            .into_iter()
            .flat_map(|bin| [bin, counts[(bin + MAX_BIN) as usize]])
            .collect(),
    )
}

pub fn sampled_votes_for_parity(reference: String, target: String) -> Result<Vec<String>, String> {
    let parse = |text: String| {
        let mut out: Vec<_> = text
            .split(',')
            .filter_map(|part| part.parse::<i64>().ok())
            .collect();
        out.sort_unstable();
        out
    };
    let wire = votes(&parse(reference), &parse(target)).unwrap_or_default();
    Ok(wire
        .as_chunks::<2>()
        .0
        .iter()
        .map(|[bin, count]| format!("{bin}:{count}"))
        .collect())
}

fn read(env: &JNIEnv<'_>, array: &JLongArray<'_>) -> Option<Vec<i64>> {
    let len = env.get_array_length(array).ok()? as usize;
    if len > MAX_CUES {
        return None;
    }
    let mut out = vec![0; len];
    env.get_long_array_region(array, 0, &mut out).ok()?;
    out.is_sorted().then_some(out)
}

fn votes_native<'local>(
    env: &JNIEnv<'local>,
    reference: &JLongArray<'local>,
    target: &JLongArray<'local>,
) -> Option<JLongArray<'local>> {
    let values = votes(&read(env, reference)?, &read(env, target)?)?;
    let wire = env.new_long_array(values.len() as i32).ok()?;
    env.set_long_array_region(&wire, 0, &values).ok()?;
    Some(wire)
}

// SAFETY: This exact export matches DesktopSampledVotes.countNative and is unique.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopSampledVotes_countNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    reference: JLongArray<'local>,
    target: JLongArray<'local>,
) -> jlongArray {
    votes_native(&env, &reference, &target).map_or(std::ptr::null_mut(), JLongArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::votes;

    #[test]
    fn preserves_first_seen_order_and_half_bin_rounding() {
        assert_eq!(
            votes(&[0, 0], &[-125, 125, 180_000, 180_001]),
            Some(vec![1, 2, 0, 2, -720, 2])
        );
    }

    #[test]
    fn leaves_unbounded_timestamps_to_kotlin() {
        assert!(votes(&[i64::MAX], &[0]).is_none());
    }
}

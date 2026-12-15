#![deny(unsafe_code)]

use jni::{
    JNIEnv,
    objects::{JClass, JDoubleArray, JLongArray},
    sys::jdoubleArray,
};

#[path = "sweep.rs"]
mod sweep;

const MAX_BINS: usize = 288_001;
const MAX_BATCH: i32 = 512;
const MAX_OFFSET: i32 = 1_000_000;

pub struct Timeline {
    // Padding keeps the shifted window readable at either boundary.
    words: Vec<u64>,
    prefix: Vec<u32>,
    len: i32,
    first: i32,
    last: i32,
    total: u32,
}

impl Timeline {
    fn new(mut packed: Vec<u64>, len: usize) -> Option<Self> {
        if len > MAX_BINS || packed.len() != len.div_ceil(64) {
            return None;
        }
        if let Some(last) = packed.last_mut() {
            let tail = len % 64;
            if tail != 0 {
                *last &= low_bits(tail as u32);
            }
        }
        let mut first = 0;
        let mut last = -1;
        let mut total = 0;
        let mut prefix = Vec::with_capacity(packed.len() + 1);
        for (index, word) in packed.iter().copied().enumerate() {
            prefix.push(total);
            if word == 0 {
                continue;
            }
            if total == 0 {
                first = index as i32 * 64 + word.trailing_zeros() as i32;
            }
            last = index as i32 * 64 + 63 - word.leading_zeros() as i32;
            total += word.count_ones();
        }
        prefix.push(total);
        let mut words = Vec::with_capacity(packed.len() + 2);
        words.push(0);
        words.extend(packed);
        words.push(0);
        Some(Self {
            words,
            prefix,
            len: len as i32,
            first,
            last,
            total,
        })
    }

    fn before(&self, bit: i32) -> u32 {
        let index = (bit >> 6) as usize;
        self.prefix[index] + (self.words[index + 1] & low_bits(bit as u32 & 63)).count_ones()
    }
}

fn low_bits(count: u32) -> u64 {
    if count == 64 {
        u64::MAX
    } else {
        (1u64 << count) - 1
    }
}

fn overlap(reference: &Timeline, target: &Timeline, offset: i32, start: i32, end: i32) -> u32 {
    let target_start = (start >> 6) as usize + 1;
    let target_end = (end >> 6) as usize + 1;
    let reference_start = ((start >> 6) + (offset >> 6) + 1) as usize;
    let target_words = &target.words[target_start..=target_end];
    let start_mask = u64::MAX << (start & 63);
    let end_mask = low_bits((end as u32 & 63) + 1);
    let shift = offset as u32 & 63;
    let mut total = 0;

    if shift == 0 {
        let aligned = &reference.words[reference_start..reference_start + target_words.len()];
        total = (target_words[0] & aligned[0] & start_mask).count_ones();
        if let Some((last, rest)) = target_words[1..].split_last() {
            total += (*last & aligned[aligned.len() - 1] & end_mask).count_ones();
            for (&target_word, &reference_word) in rest.iter().zip(&aligned[1..]) {
                total += (target_word & reference_word).count_ones();
            }
        } else {
            total -= (target_words[0] & aligned[0] & start_mask & !end_mask).count_ones();
        }
    } else {
        let aligned = &reference.words[reference_start..reference_start + target_words.len() + 1];
        let align = |lo: u64, hi: u64| (lo >> shift) | (hi << (64 - shift));
        let initial = target_words[0] & align(aligned[0], aligned[1]) & start_mask;
        if let Some((last, rest)) = target_words[1..].split_last() {
            total += initial.count_ones();
            let last_index = target_words.len() - 1;
            total += (*last & align(aligned[last_index], aligned[last_index + 1]) & end_mask)
                .count_ones();
            for (&target_word, low_high) in rest.iter().zip(aligned[1..].windows(2)) {
                total += (target_word & align(low_high[0], low_high[1])).count_ones();
            }
        } else {
            total = (initial & end_mask).count_ones();
        }
    }
    total
}

pub fn score(reference: &Timeline, target: &Timeline, offset: i32) -> Option<f64> {
    if target.total == 0 || reference.total == 0 {
        return None;
    }
    let start = 0.max(-offset);
    let end = (target.len - 1).min(reference.len - 1 - offset);
    if end < start {
        return None;
    }
    let visible = target.before(end + 1) - target.before(start);
    if visible == 0 {
        return None;
    }
    let window_start = 0.max(target.first + offset);
    let window_end = (reference.len - 1).min(target.last + offset);
    if window_end < window_start {
        return None;
    }
    let reference_active = reference.before(window_end + 1) - reference.before(window_start);
    if reference_active == 0 {
        return None;
    }
    let intersection = f64::from(overlap(reference, target, offset, start, end));
    let precision = intersection / f64::from(visible);
    let recall = intersection / f64::from(reference_active);
    let visibility = f64::from(visible) / f64::from(target.total);
    Some((precision * 0.72 + recall * 0.28) * (0.85 + 0.15 * visibility.clamp(0.0, 1.0)))
}

/// Inclusive bounds of one third of the active target timeline.
pub fn active_segment(timeline: &Timeline, segment: i32) -> Option<(i32, i32)> {
    if timeline.total == 0 || !(0..3).contains(&segment) {
        return None;
    }
    let span = timeline.last - timeline.first + 1;
    let first = timeline.first + span * segment / 3;
    let last = timeline.first + span * (segment + 1) / 3 - 1;
    (first <= last).then_some((first, last))
}

/// Unlike coarse scoring, this counts target activity outside the overlap as missed.
pub fn segment_score(
    reference: &Timeline,
    target: &Timeline,
    offset: i32,
    first: i32,
    last: i32,
    precision_only: bool,
) -> Option<f64> {
    if !(-MAX_OFFSET..=MAX_OFFSET).contains(&offset)
        || first < 0
        || last < first
        || last >= target.len
    {
        return None;
    }
    let visible = target.before(last + 1) - target.before(first);
    if visible == 0 {
        return None;
    }
    let first_visible = first.max(-offset);
    let last_visible = last.min(reference.len - 1 - offset);
    if first_visible > last_visible {
        return precision_only.then_some(0.0);
    }
    let intersection = f64::from(overlap(
        reference,
        target,
        offset,
        first_visible,
        last_visible,
    ));
    let precision = intersection / f64::from(visible);
    if precision_only {
        return Some(precision);
    }
    let ref_active =
        reference.before(last_visible + offset + 1) - reference.before(first_visible + offset);
    if ref_active == 0 {
        return None;
    }
    let recall = intersection / f64::from(ref_active);
    Some(precision * 0.72 + recall * 0.28)
}

pub fn fixture(input: &str) -> Option<Timeline> {
    let len = input.encode_utf16().count();
    if len > MAX_BINS {
        return None;
    }
    let mut packed = vec![0u64; len.div_ceil(64)];
    for (index, unit) in input.encode_utf16().enumerate() {
        if unit == u16::from(b'1') {
            packed[index / 64] |= 1u64 << (index % 64);
        }
    }
    Timeline::new(packed, len)
}

fn checked_range(first: i64, count: i64, limit: i32) -> Option<std::ops::Range<i32>> {
    let first = i32::try_from(first).ok()?;
    let count = i32::try_from(count).ok()?;
    if !(-MAX_OFFSET..=MAX_OFFSET).contains(&first) || !(1..=limit).contains(&count) {
        return None;
    }
    Some(first..first + count)
}

pub fn coarse_scores_for_parity(
    reference_bits: String,
    target_bits: String,
    first: i64,
    count: i64,
) -> Result<Vec<String>, String> {
    // The Java bridge narrows arguments to Kotlin Int before the function call.
    let Some(offsets) = checked_range(
        i64::from(first as i32),
        i64::from(count as i32),
        sweep::MAX_SWEEP,
    ) else {
        return Ok(Vec::new());
    };
    if reference_bits.encode_utf16().count() > 58_000 || target_bits.encode_utf16().count() > 58_000
    {
        return Ok(Vec::new());
    }
    let (Some(reference), Some(target)) = (fixture(&reference_bits), fixture(&target_bits)) else {
        return Ok(Vec::new());
    };
    Ok(
        sweep::score_sweep(&reference, &target, offsets, || Some(()))
            .unwrap_or_default()
            .into_iter()
            .map(|value| {
                if value.is_nan() {
                    "-".into()
                } else {
                    (value.to_bits() as i64).to_string()
                }
            })
            .collect(),
    )
}

pub fn read_timeline(env: &JNIEnv, array: &JLongArray, len: i32) -> Option<Timeline> {
    let len = usize::try_from(len).ok()?;
    if len > MAX_BINS {
        return None;
    }
    let count = len.div_ceil(64);
    if env.get_array_length(array).ok()? as usize != count {
        return None;
    }
    let mut words = vec![0i64; count];
    env.get_long_array_region(array, 0, &mut words).ok()?;
    Timeline::new(words.into_iter().map(|word| word as u64).collect(), len)
}

#[expect(
    unsafe_code,
    reason = "The JVM resolves this exact native method symbol"
)]
// SAFETY: This is the unique JNI name and matches the JVM static native declaration.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopCoarseActivityScores_scoreNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    reference: JLongArray<'local>,
    reference_bins: i32,
    target: JLongArray<'local>,
    target_bins: i32,
    first: i32,
    count: i32,
) -> jdoubleArray {
    std::panic::catch_unwind(|| {
        if reference_bins > 58_000 || target_bins > 58_000 {
            return None;
        }
        let offsets = checked_range(i64::from(first), i64::from(count), MAX_BATCH)?;
        let reference = read_timeline(&env, &reference, reference_bins)?;
        let target = read_timeline(&env, &target, target_bins)?;
        let values: Vec<f64> = offsets
            .map(|offset| score(&reference, &target, offset).unwrap_or(f64::NAN))
            .collect();
        let output = env.new_double_array(count).ok()?;
        env.set_double_array_region(&output, 0, &values).ok()?;
        Some(JDoubleArray::into_raw(output))
    })
    .ok()
    .flatten()
    .unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn counts_bits_across_zero_padded_edges() {
        let reference = fixture(&("0".repeat(64) + "1101")).unwrap();
        let target = fixture("1101").unwrap();
        assert_eq!(score(&reference, &target, 64), Some(1.0));
        assert_eq!(score(&reference, &target, -6), None);
        assert_eq!(
            score(&reference, &target, 65),
            Some((0.72 * 0.5 + 0.28 * 0.5) * (0.85 + 0.15 * (2.0 / 3.0)))
        );
    }

    #[test]
    fn rejects_bad_batches_and_empty_activity() {
        assert!(checked_range(0, 513, MAX_BATCH).is_none());
        assert!(checked_range(i64::MAX, 10, MAX_BATCH).is_none());
        let no_activity = fixture("000").unwrap();
        assert_eq!(score(&no_activity, &no_activity, 0), None);
    }
}

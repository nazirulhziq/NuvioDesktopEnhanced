#![deny(unsafe_code)]

use jni::{
    JNIEnv,
    objects::{JClass, JLongArray, JObject, JValue},
    sys::jobject,
};

const MAX_TIMELINE: i64 = 8 * 60 * 60 * 1000;
const MAX_DURATION: i64 = 20_000;
const MAX_CUES: usize = 32_000;

struct Timeline {
    packed: Vec<i64>,
    prefix: Vec<i32>,
    first: i32,
    last: i32,
}

fn round_positive(value: f64) -> i64 {
    // Kotlin/JVM rounds a tie towards positive infinity.
    let floor = value.floor();
    floor as i64 + i64::from(value - floor >= 0.5)
}

fn low_bits(count: u32) -> u64 {
    if count == 64 {
        u64::MAX
    } else {
        (1u64 << count) - 1
    }
}

fn build(intervals: &[[i64; 2]], scale: f64, bin_ms: i64) -> Option<Timeline> {
    if !(0.94..=1.06).contains(&scale)
        || intervals.is_empty()
        || intervals.len() > MAX_CUES
        || !(100..=86_400_000).contains(&bin_ms)
    {
        return None;
    }
    let mut scaled = Vec::with_capacity(intervals.len());
    let mut max_end = 0;
    for &[start, end] in intervals {
        let safe_start = start.max(0);
        if safe_start > 100_000_000 {
            return None;
        }
        let safe_end = end.clamp(safe_start + 1, safe_start + MAX_DURATION);
        let start = round_positive(safe_start as f64 * scale);
        let end = round_positive(safe_end as f64 * scale).max(start + 1);
        if end > MAX_TIMELINE {
            return None;
        }
        let first = (start / bin_ms) as usize;
        let after = ((end + bin_ms - 1) / bin_ms) as usize;
        scaled.push((first, after.max(first + 1)));
        max_end = max_end.max(end);
    }

    let size = ((max_end + bin_ms) / bin_ms) as usize;
    let mut packed = vec![0i64; size.div_ceil(64)];
    let mut first = size;
    let mut last = 0;
    for (start, after) in scaled {
        let end = after - 1;
        first = first.min(start);
        last = last.max(end);
        let start_word = start >> 6;
        let end_word = end >> 6;
        let start_mask = u64::MAX << (start & 63);
        let end_mask = low_bits((end as u32 & 63) + 1);
        if start_word == end_word {
            packed[start_word] |= (start_mask & end_mask) as i64;
        } else {
            packed[start_word] |= start_mask as i64;
            packed[start_word + 1..end_word].fill(-1);
            packed[end_word] |= end_mask as i64;
        }
    }

    let mut prefix = vec![0i32; size + 1];
    let mut count = 0;
    for (&word, output) in packed.iter().zip(prefix[1..].chunks_mut(64)) {
        if word == 0 {
            output.fill(count);
        } else if word == -1 {
            for value in output {
                count += 1;
                *value = count;
            }
        } else {
            let mut bits = word as u64;
            for value in output {
                count += (bits & 1) as i32;
                *value = count;
                bits >>= 1;
            }
        }
    }
    Some(Timeline {
        packed,
        prefix,
        first: first as i32,
        last: last as i32,
    })
}

pub fn activity_timeline_for_parity(
    intervals: String,
    scale_text: String,
    bin_ms: i64,
) -> Result<Vec<String>, String> {
    let Ok(scale) = scale_text.trim().parse::<f64>() else {
        return Ok(Vec::new());
    };
    if intervals.split(';').count() > 2048 {
        return Ok(Vec::new());
    }
    let values: Option<Vec<[i64; 2]>> = intervals
        .split(';')
        .map(|interval| {
            let (start, end) = interval.split_once(':')?;
            Some([start.parse().ok()?, end.parse().ok()?])
        })
        .collect();
    let Some(timeline) = values.and_then(|data| build(&data, scale, bin_ms)) else {
        return Ok(Vec::new());
    };
    Ok(vec![
        timeline.first.to_string(),
        timeline.last.to_string(),
        timeline
            .packed
            .iter()
            .map(ToString::to_string)
            .collect::<Vec<_>>()
            .join(","),
        timeline
            .prefix
            .iter()
            .map(ToString::to_string)
            .collect::<Vec<_>>()
            .join(","),
    ])
}

#[expect(
    unsafe_code,
    reason = "The JVM resolves this exact native method symbol"
)]
// SAFETY: This is the unique JNI name and matches the JVM static native declaration.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopActivityTimeline_buildNative<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    endpoints: JLongArray<'local>,
    scale: f64,
    bin_ms: i64,
) -> jobject {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let length = env.get_array_length(&endpoints).ok()? as usize;
        if length == 0 || !length.is_multiple_of(2) || length / 2 > MAX_CUES {
            return None;
        }
        let mut raw = vec![0i64; length];
        env.get_long_array_region(&endpoints, 0, &mut raw).ok()?;
        let (pairs, remainder) = raw.as_chunks::<2>();
        if !remainder.is_empty() {
            return None;
        }
        let timeline = build(pairs, scale, bin_ms)?;
        let packed = env.new_long_array(timeline.packed.len() as i32).ok()?;
        env.set_long_array_region(&packed, 0, &timeline.packed)
            .ok()?;
        let prefix = env.new_int_array(timeline.prefix.len() as i32).ok()?;
        env.set_int_array_region(&prefix, 0, &timeline.prefix)
            .ok()?;
        env.new_object(
            "com/nuvio/app/features/autosync/ActivityTimeline",
            "([J[III)V",
            &[
                JValue::Object(&packed),
                JValue::Object(&prefix),
                JValue::Int(timeline.first),
                JValue::Int(timeline.last),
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
    fn keeps_empty_trailing_bin_and_word_boundaries() {
        let result = build(&[[0, 100], [6300, 6500]], 1.0, 100).unwrap();
        assert_eq!(result.packed, [i64::MIN | 1, 1]);
        assert_eq!((result.first, result.last), (0, 64));
        assert_eq!(&result.prefix[63..], &[1, 2, 3, 3]);
    }

    #[test]
    fn clips_invalid_intervals_and_rejects_out_of_range_timelines() {
        let result = build(&[[-100, -5], [100, 0]], 1.0, 100).unwrap();
        assert_eq!(result.prefix, [0, 1, 2]);
        assert!(build(&[[MAX_TIMELINE, MAX_TIMELINE + 1]], 1.0, 100).is_none());
        assert!(build(&[[0, 10]], 1.2, 100).is_none());
    }
}

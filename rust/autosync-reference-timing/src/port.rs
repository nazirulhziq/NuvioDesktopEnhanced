use jni::{
    JNIEnv,
    objects::{JClass, JIntArray, JLongArray},
    sys::jintArray,
};
use std::collections::HashMap;

#[derive(Eq, Hash, PartialEq)]
struct Fingerprint {
    length: usize,
    first: Option<i64>,
    last: Option<i64>,
    hash: i64,
}

fn group(tracks: &[&[i64]]) -> Vec<usize> {
    let mut by_fingerprint = HashMap::new();
    let mut buckets: Vec<Vec<Vec<usize>>> = Vec::new();

    for (index, &track) in tracks.iter().enumerate() {
        let fingerprint = Fingerprint {
            length: track.len(),
            first: track.first().copied(),
            last: track.iter().rev().nth(1).copied(),
            hash: track.iter().fold(1_125_899_906_842_597i64, |hash, &value| {
                hash.wrapping_mul(31).wrapping_add(value)
            }),
        };
        let bucket = *by_fingerprint.entry(fingerprint).or_insert_with(|| {
            let bucket = buckets.len();
            buckets.push(Vec::new());
            bucket
        });
        let groups = &mut buckets[bucket];
        if let Some(existing) = groups.iter_mut().find(|ids| tracks[ids[0]] == track) {
            existing.push(index);
        } else {
            groups.push(vec![index]);
        }
    }

    let mut packed = Vec::with_capacity(tracks.len() * 2);
    for group in buckets.into_iter().flatten() {
        packed.push(group.len());
        packed.extend(group);
    }
    packed
}

pub fn reference_timing_for_parity(raw: String, mode: String) -> Result<Vec<i64>, String> {
    if mode != "group" || raw.is_empty() {
        return Ok(Vec::new());
    }
    let tracks: Vec<Vec<i64>> = raw
        .split(';')
        .map(|row| {
            row.split(',')
                .filter_map(|value| value.parse().ok())
                .collect()
        })
        .collect();
    if tracks.iter().any(|track| track.len() % 2 != 0) {
        return Ok(Vec::new());
    }
    let tracks: Vec<_> = tracks.iter().map(Vec::as_slice).collect();
    Ok(group(&tracks).into_iter().map(|item| item as i64).collect())
}

fn native<'local>(
    env: &JNIEnv<'local>,
    times: &JLongArray<'local>,
    lengths: &JIntArray<'local>,
) -> Option<JIntArray<'local>> {
    let count = env.get_array_length(times).ok()?;
    let track_count = env.get_array_length(lengths).ok()?;
    if count > 1_000_000 || track_count > 1_000 {
        return None;
    }
    let mut times_buffer = vec![0; count as usize];
    let mut lengths_buffer = vec![0; track_count as usize];
    env.get_long_array_region(times, 0, &mut times_buffer)
        .ok()?;
    env.get_int_array_region(lengths, 0, &mut lengths_buffer)
        .ok()?;
    let mut remaining = times_buffer.as_slice();
    let mut tracks = Vec::with_capacity(lengths_buffer.len());
    for length in lengths_buffer {
        let width = usize::try_from(length).ok()?.checked_mul(2)?;
        let (timeline, tail) = remaining.split_at_checked(width)?;
        tracks.push(timeline);
        remaining = tail;
    }
    if !remaining.is_empty() {
        return None;
    }
    let packed: Vec<i32> = group(&tracks).into_iter().map(|item| item as i32).collect();
    let result = env.new_int_array(i32::try_from(packed.len()).ok()?).ok()?;
    env.set_int_array_region(&result, 0, &packed).ok()?;
    Some(result)
}

// SAFETY: JNI resolves this symbol to DesktopReferenceTiming.groupNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopReferenceTiming_groupNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    times: JLongArray<'local>,
    lengths: JIntArray<'local>,
) -> jintArray {
    native(&env, &times, &lengths).map_or(std::ptr::null_mut(), JIntArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::group;

    #[test]
    fn preserves_bucket_order_without_merging_a_fingerprint_collision() {
        let first = &[1, 70, 100, 200, 200, 342];
        let collision = &[1, 71, 69, 200, 200, 342];
        assert_eq!(
            group(&[first, &[10, 20], collision, first]),
            [2, 0, 3, 1, 2, 1, 1]
        );
    }

    #[test]
    fn groups_empty_timelines_and_compares_end_times() {
        assert_eq!(
            group(&[&[], &[9, 10], &[], &[9, 11]]),
            [2, 0, 2, 1, 1, 1, 3]
        );
        assert!(group(&[]).is_empty());
    }
}

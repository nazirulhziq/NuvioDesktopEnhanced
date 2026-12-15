use jni::{
    JNIEnv,
    objects::{JClass, JIntArray, JLongArray, JObjectArray},
    sys::jintArray,
};

#[inline(always)]
fn group(tracks: &[Vec<i64>]) -> Vec<i32> {
    let totals: Vec<u32> = tracks
        .iter()
        .map(|track| track.iter().map(|word| word.count_ones()).sum())
        .collect();
    let mut representatives: Vec<usize> = Vec::new();
    let mut result = Vec::with_capacity(tracks.len());
    for (index, track) in tracks.iter().enumerate() {
        let representative = representatives
            .iter()
            .copied()
            .find(|&candidate| {
                let common: u32 = track
                    .iter()
                    .zip(&tracks[candidate])
                    .map(|(a, b)| (a & b).count_ones())
                    .sum();
                let union = totals[index] + totals[candidate] - common;
                union != 0 && f64::from(common) / f64::from(union) >= 0.90
            })
            .unwrap_or_else(|| {
                representatives.push(index);
                index
            });
        result.push(representative as i32);
    }
    result
}

#[cfg(any(target_arch = "x86", target_arch = "x86_64"))]
#[target_feature(enable = "popcnt")]
fn accelerated_group(tracks: &[Vec<i64>]) -> Vec<i32> {
    group(tracks)
}

fn group_tracks(tracks: &[Vec<i64>]) -> Vec<i32> {
    #[cfg(any(target_arch = "x86", target_arch = "x86_64"))]
    if std::is_x86_feature_detected!("popcnt") {
        // SAFETY: the feature check above confirms that this CPU supports POPCNT.
        return unsafe { accelerated_group(tracks) };
    }
    group(tracks)
}

pub fn reference_groups_for_parity(raw: String) -> Result<Vec<i64>, String> {
    let tracks: Vec<_> = raw
        .split(';')
        .take(8)
        .map(|track| {
            track
                .split(',')
                .filter_map(|part| part.parse::<i64>().ok())
                .collect()
        })
        .collect();
    Ok(group_tracks(&tracks).into_iter().map(i64::from).collect())
}

fn group_native<'local>(
    env: &mut JNIEnv<'local>,
    input: &JObjectArray<'local>,
) -> Option<JIntArray<'local>> {
    let size = env.get_array_length(input).ok()?;
    if size > 8 {
        return None;
    }
    let mut tracks = Vec::with_capacity(size as usize);
    for index in 0..size {
        let array = JLongArray::from(env.get_object_array_element(input, index).ok()?);
        let len = env.get_array_length(&array).ok()? as usize;
        if len > 4_501 {
            return None;
        }
        let mut words = vec![0; len];
        env.get_long_array_region(&array, 0, &mut words).ok()?;
        tracks.push(words);
    }
    let output = env.new_int_array(size).ok()?;
    env.set_int_array_region(&output, 0, &group_tracks(&tracks))
        .ok()?;
    Some(output)
}

// SAFETY: This unique JNI symbol matches DesktopReferenceGroups.groupNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopReferenceGroups_groupNative<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    tracks: JObjectArray<'local>,
) -> jintArray {
    group_native(&mut env, &tracks).map_or(std::ptr::null_mut(), JIntArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::reference_groups_for_parity;

    #[test]
    fn compares_to_representatives_and_keeps_the_first_match() {
        // Each adjacent pair reaches 90%, but the first and third do not.
        assert_eq!(
            reference_groups_for_parity("511;1023;1022".into()),
            Ok(vec![0, 0, 2])
        );
    }
    #[test]
    fn empty_activity_does_not_create_a_match() {
        assert_eq!(
            reference_groups_for_parity(";0;1;1,0".into()),
            Ok(vec![0, 1, 2, 2])
        );
    }
}

use jni::{
    JNIEnv,
    objects::{JClass, JLongArray},
    sys::jlongArray,
};

const MAX_VALUES: usize = 400_000;

fn mapped_time(time: i64, boundaries: &[[i64; 2]], scale: f64, intercept: f64) -> i64 {
    let center = boundaries.partition_point(|entry| entry[0] < time);
    let first = center.saturating_sub(2);
    let after = (center + 3).min(boundaries.len());
    let best = boundaries[first..after]
        .iter()
        .map(|&[original, adjusted]| (original.wrapping_sub(time).wrapping_abs(), adjusted))
        .min_by_key(|&(error, _)| error);
    if let Some((error, adjusted)) = best
        && error <= 500
    {
        return adjusted.max(0);
    }
    let affine = time as f64 * scale + intercept;
    let whole = affine as i64;
    whole
        .saturating_add(i64::from(affine - whole as f64 >= 0.5))
        .max(0)
}

fn map_queries(cues: &[i64], queries: &[i64], scale: f64, intercept: f64) -> Option<Vec<i64>> {
    let (cues, remainder) = cues.as_chunks::<4>();
    if !remainder.is_empty()
        || !queries.len().is_multiple_of(2)
        || !scale.is_finite()
        || !intercept.is_finite()
    {
        return None;
    }
    let mut starts: Vec<_> = cues.iter().map(|cue| [cue[0], cue[2]]).collect();
    let mut ends: Vec<_> = cues.iter().map(|cue| [cue[1], cue[3]]).collect();
    // Equal originals must retain their input order, just as in Kotlin's stable sort.
    starts.sort_by_key(|entry| entry[0]);
    ends.sort_by_key(|entry| entry[0]);
    let values = queries
        .iter()
        .enumerate()
        .map(|(i, &t)| {
            let boundaries = if i % 2 == 0 { &starts } else { &ends };
            mapped_time(t, boundaries, scale, intercept)
        })
        .collect();
    Some(values)
}

pub fn subtitle_boundary_queries_for_parity(
    cue_text: String,
    query_text: String,
    scale_permille: i64,
    offset: i64,
) -> Result<Vec<String>, String> {
    let parse = |text: String| {
        text.split(',')
            .filter_map(|part| part.parse::<i64>().ok())
            .collect::<Vec<_>>()
    };
    Ok(map_queries(
        &parse(cue_text),
        &parse(query_text),
        f64::from(scale_permille as i32) / 1000.0,
        offset as f64,
    )
    .map_or_else(Vec::new, |times| {
        times.iter().map(ToString::to_string).collect()
    }))
}

fn read(env: &JNIEnv<'_>, array: &JLongArray<'_>) -> Option<Vec<i64>> {
    let len = env.get_array_length(array).ok()? as usize;
    if len > MAX_VALUES {
        return None;
    }
    let mut values = vec![0; len];
    env.get_long_array_region(array, 0, &mut values).ok()?;
    Some(values)
}

fn map_native<'local>(
    env: &JNIEnv<'local>,
    cues: &JLongArray<'local>,
    queries: &JLongArray<'local>,
    scale: f64,
    intercept: f64,
) -> Option<JLongArray<'local>> {
    let values = map_queries(&read(env, cues)?, &read(env, queries)?, scale, intercept)?;
    let output = env.new_long_array(values.len() as i32).ok()?;
    env.set_long_array_region(&output, 0, &values).ok()?;
    Some(output)
}

// SAFETY: JNI resolves this unique symbol to DesktopSubtitleBoundaries.mapNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopSubtitleBoundaries_mapNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    cues: JLongArray<'local>,
    queries: JLongArray<'local>,
    scale: f64,
    intercept: f64,
) -> jlongArray {
    map_native(&env, &cues, &queries, scale, intercept)
        .map_or(std::ptr::null_mut(), JLongArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::map_queries;

    #[test]
    fn keeps_boundary_ties_stable_and_uses_affine_past_tolerance() {
        let cues = [
            1000, 1300, 50, 60, 1000, 1300, 70, 80, 2000, 2300, 900, 1000,
        ];
        assert_eq!(
            map_queries(&cues, &[1000, 1300, 1500, 1800, 451, 799], 1.0, 20.0),
            Some(vec![50, 60, 50, 60, 471, 819])
        );
    }

    #[test]
    fn clamps_negative_affine_times_and_rounds_halves_up() {
        assert_eq!(map_queries(&[], &[5, -5], 0.5, 0.0), Some(vec![3, 0]));
    }
}

use jni::{
    JNIEnv,
    objects::{JCharArray, JClass, JIntArray, JLongArray},
    sys::jintArray,
};

fn deduplicate(rows: &[[i64; 2]]) -> Vec<usize> {
    let mut sorted: Vec<_> = (0..rows.len()).collect();
    sorted.sort_by_key(|&index| rows[index][0]);
    let mut chosen = Vec::<usize>::with_capacity(sorted.len());
    for index in sorted {
        let [start, text] = rows[index];
        if let Some(previous) = chosen.last_mut() {
            let [previous_start, previous_text] = rows[*previous];
            if previous_start.wrapping_sub(start).wrapping_abs() <= 125
                && (previous_text == 0 || text == 0 || previous_text == text)
            {
                if previous_text == 0 && text != 0 {
                    *previous = index;
                }
                continue;
            }
        }
        chosen.push(index);
    }
    chosen
}

struct Rank<'a> {
    promoted: bool,
    affinity: f64,
    suitability: f64,
    sdh: bool,
    key: &'a [u16],
}

fn java_float(value: i64) -> f64 {
    let value = f64::from_bits(value as u64);
    if value.is_nan() { f64::NAN } else { value }
}

fn order(rows: &[Rank<'_>]) -> Vec<usize> {
    let mut indices: Vec<_> = (0..rows.len()).collect();
    indices.sort_by(|&left, &right| {
        let left = &rows[left];
        let right = &rows[right];
        right
            .promoted
            .cmp(&left.promoted)
            .then_with(|| right.affinity.total_cmp(&left.affinity))
            .then_with(|| right.suitability.total_cmp(&left.suitability))
            .then_with(|| left.sdh.cmp(&right.sdh))
            .then_with(|| left.key.cmp(right.key))
    });
    indices
}

fn rank(packed: &[i64], mut keys: &[u16]) -> Option<Vec<usize>> {
    let (rows, tail) = packed.as_chunks::<5>();
    if !tail.is_empty() {
        return None;
    }
    let mut positions = Vec::with_capacity(rows.len());
    for &[promoted, affinity, suitability, sdh, length] in rows {
        let (key, rest) = keys.split_at_checked(usize::try_from(length).ok()?)?;
        keys = rest;
        positions.push(Rank {
            promoted: promoted != 0,
            affinity: java_float(affinity),
            suitability: java_float(suitability),
            sdh: sdh != 0,
            key,
        });
    }
    keys.is_empty().then(|| order(&positions))
}

pub fn reference_preparation_for_parity(raw: String, mode: String) -> Result<Vec<i64>, String> {
    let unpack = |raw: &str| {
        raw.split(',')
            .filter_map(|field| field.parse::<i64>().ok())
            .collect::<Vec<_>>()
    };
    let rows = match mode.as_str() {
        "dedup" => {
            let packed = unpack(&raw);
            let (rows, rest) = packed.as_chunks::<2>();
            if !rest.is_empty() {
                return Ok(Vec::new());
            }
            let rows: Vec<_> = rows
                .iter()
                .map(|&[start, text]| [start, i64::from(text as i32)])
                .collect();
            Some(deduplicate(&rows))
        }
        "rank" => {
            let mut packed = Vec::new();
            let mut keys = Vec::new();
            for row in raw.split(';').map(unpack) {
                let Some((&[promoted, affinity, suitability, sdh], key)) =
                    row.split_first_chunk::<4>()
                else {
                    return Ok(Vec::new());
                };
                packed.extend([promoted, affinity, suitability, sdh, key.len() as i64]);
                for &character in key {
                    let Ok(character) = u16::try_from(character) else {
                        return Ok(Vec::new());
                    };
                    keys.push(character);
                }
            }
            rank(&packed, &keys)
        }
        _ => None,
    };
    Ok(rows
        .unwrap_or_default()
        .into_iter()
        .map(|index| index as i64)
        .collect())
}

fn output<'local>(env: &JNIEnv<'local>, indices: Vec<usize>) -> Option<JIntArray<'local>> {
    let indices: Vec<_> = indices.into_iter().map(|index| index as i32).collect();
    let result = env.new_int_array(i32::try_from(indices.len()).ok()?).ok()?;
    env.set_int_array_region(&result, 0, &indices).ok()?;
    Some(result)
}

fn native_rank<'local>(
    env: &JNIEnv<'local>,
    rows: &JLongArray<'local>,
    keys: &JCharArray<'local>,
) -> Option<JIntArray<'local>> {
    let rows_length = env.get_array_length(rows).ok()?;
    let keys_length = env.get_array_length(keys).ok()?;
    if rows_length > 5000 || keys_length > 65_536 {
        return None;
    }
    let mut packed = vec![0; rows_length as usize];
    let mut names = vec![0; keys_length as usize];
    env.get_long_array_region(rows, 0, &mut packed).ok()?;
    env.get_char_array_region(keys, 0, &mut names).ok()?;
    output(env, rank(&packed, &names)?)
}

fn native_dedup<'local>(
    env: &JNIEnv<'local>,
    cues: &JLongArray<'local>,
) -> Option<JIntArray<'local>> {
    let count = env.get_array_length(cues).ok()?;
    if count > 40_000 {
        return None;
    }
    let mut packed = vec![0; count as usize];
    env.get_long_array_region(cues, 0, &mut packed).ok()?;
    let (rows, rest) = packed.as_chunks::<2>();
    if !rest.is_empty() {
        return None;
    }
    output(env, deduplicate(rows))
}

// SAFETY: JNI resolves this export to DesktopReferencePreparation.orderNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopReferencePreparation_orderNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    rows: JLongArray<'local>,
    keys: JCharArray<'local>,
) -> jintArray {
    native_rank(&env, &rows, &keys).map_or(std::ptr::null_mut(), JIntArray::into_raw)
}

// SAFETY: JNI resolves this export to DesktopReferencePreparation.dedupNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopReferencePreparation_dedupNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    cues: JLongArray<'local>,
) -> jintArray {
    native_dedup(&env, &cues).map_or(std::ptr::null_mut(), JIntArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::{deduplicate, rank};

    #[test]
    fn prefers_nearby_text_over_an_empty_cue_but_keeps_distinct_dialogue() {
        assert_eq!(
            deduplicate(&[[500, 1], [400, 0], [520, 1], [530, 2], [950, 1]]),
            [0, 3, 4]
        );
    }

    #[test]
    fn ranks_nan_like_java_and_uses_utf16_for_keys() {
        let nan = f64::NAN.to_bits() as i64;
        assert_eq!(
            rank(
                &[1, 0, 0, 0, 1, 1, nan, 0, 0, 0, 1, 0, 0, 0, 1],
                &[0xe000, 0xd800]
            ),
            Some(vec![1, 2, 0])
        );
    }
}

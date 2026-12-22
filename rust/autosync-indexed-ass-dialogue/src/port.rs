use jni::{
    JNIEnv,
    objects::{JClass, JIntArray, JLongArray},
    sys::jintArray,
};

const MIN_DIALOGUE: usize = 20;
const MAX_CUES: usize = 100_000;
const BURST_RADIUS_MS: i64 = 1000;
const BURST_SIZE: usize = 5;

fn is_burst(rows: &[[i64; 3]], order: &[usize], index: usize, center: i64) -> bool {
    let before = order[..index]
        .iter()
        .rev()
        .take_while(|&&candidate| center.wrapping_sub(rows[candidate][0]) <= BURST_RADIUS_MS);
    let after = order[index + 1..]
        .iter()
        .take_while(|&&candidate| rows[candidate][0].wrapping_sub(center) <= BURST_RADIUS_MS);
    before.chain(after).nth(BURST_SIZE - 2).is_some()
}

// An empty selection asks the JVM to keep the original cues in their original order.
fn filter(rows: &[[i64; 3]]) -> Vec<i32> {
    if rows.len() < MIN_DIALOGUE {
        return Vec::new();
    }
    let mut order: Vec<usize> = (0..rows.len()).collect();
    if !rows.is_sorted_by_key(|row| row[0]) {
        order.sort_by_key(|&index| rows[index][0]);
    }
    let mut dialogue = Vec::with_capacity(rows.len());
    for (index, &original) in order.iter().enumerate() {
        let [start, end, estimated] = rows[original];
        if estimated == 0 && !(300..=12_000).contains(&end.wrapping_sub(start)) {
            continue;
        }
        if !is_burst(rows, &order, index, start) {
            dialogue.push(original as i32);
        }
    }
    if dialogue.len() < MIN_DIALOGUE {
        dialogue.clear();
    }
    dialogue
}

pub fn indexed_ass_dialogue_for_parity(raw: String) -> Result<Vec<i64>, String> {
    let values: Vec<i64> = raw
        .split(',')
        .filter_map(|field| field.parse().ok())
        .collect();
    let (rows, trailing) = values.as_chunks::<3>();
    if !trailing.is_empty() {
        return Ok(Vec::new());
    }
    let selected = filter(rows);
    if selected.is_empty() {
        return Ok((0..rows.len() as i64).collect());
    }
    Ok(selected.into_iter().map(i64::from).collect())
}

fn filter_native<'local>(
    env: &JNIEnv<'local>,
    fields: &JLongArray<'local>,
) -> Option<JIntArray<'local>> {
    let length = env.get_array_length(fields).ok()? as usize;
    if !length.is_multiple_of(3) || length / 3 > MAX_CUES {
        return None;
    }
    let mut values = vec![0; length];
    env.get_long_array_region(fields, 0, &mut values).ok()?;
    let selected = filter(values.as_chunks::<3>().0);
    let result = env
        .new_int_array(i32::try_from(selected.len()).ok()?)
        .ok()?;
    if !selected.is_empty() {
        env.set_int_array_region(&result, 0, &selected).ok()?;
    }
    Some(result)
}

// SAFETY: JNI resolves this unique export to DesktopIndexedAssDialogue.filterNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopIndexedAssDialogue_filterNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    fields: JLongArray<'local>,
) -> jintArray {
    filter_native(&env, &fields).map_or(std::ptr::null_mut(), JIntArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::filter;

    #[test]
    fn removes_bursts_and_invalid_durations_but_keeps_estimated_ends() {
        let mut rows: Vec<_> = (1..=22)
            .rev()
            .map(|i| [i * 3000, i * 3000 + 300, 0])
            .collect();
        rows[0][1] -= 1;
        rows[1][1] -= 1;
        rows[1][2] = 1;
        rows.extend((0..5).map(|i| [i * 200, i * 200 + 300, 0]));
        assert_eq!(filter(&rows), (1..=21).rev().collect::<Vec<_>>());
    }

    #[test]
    fn signals_original_order_when_too_few_cues_survive() {
        let rows: Vec<_> = (0..30).rev().map(|i| [i * 5, i * 5 + 999, 0]).collect();
        assert!(filter(&rows).is_empty());
    }
}

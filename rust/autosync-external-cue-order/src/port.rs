use jni::{
    JNIEnv,
    objects::{JCharArray, JClass, JIntArray, JLongArray},
    sys::jintArray,
};
use std::collections::HashSet;

const MAX_CUES: usize = 100_000;
const MAX_TEXT: usize = 4_000_000;

fn normalize(times: &[[i64; 2]], texts: &[&[u16]]) -> Vec<i32> {
    let mut order: Vec<_> = (0..times.len()).map(|i| i as i32).collect();
    if !times.is_sorted_by_key(|times| times[0]) {
        // Equal start times must preserve the order of the input.
        order.sort_by_key(|&index| times[index as usize][0]);
    }
    let mut seen = HashSet::new();
    let mut group = order.iter().peekable();
    let mut kept = Vec::with_capacity(order.len());
    while let Some(&first) = group.next() {
        kept.push(first);
        let start = times[first as usize][0];
        if !group
            .peek()
            .is_some_and(|&&next| times[next as usize][0] == start)
        {
            continue;
        }
        seen.clear();
        seen.insert((times[first as usize][1], texts[first as usize]));
        while let Some(&index) = group.next_if(|&&next| times[next as usize][0] == start) {
            if seen.insert((times[index as usize][1], texts[index as usize])) {
                kept.push(index);
            }
        }
    }
    kept
}

pub fn external_cue_order_for_parity(
    raw_times: String,
    raw_text: String,
) -> Result<Vec<i64>, String> {
    let flat: Vec<i64> = raw_times
        .split(',')
        .filter_map(|part| part.parse().ok())
        .collect();
    let (times, trailing) = flat.as_chunks::<2>();
    let texts: Vec<Vec<u16>> = raw_text
        .split('\u{1f}')
        .map(|text| text.encode_utf16().collect())
        .collect();
    if !trailing.is_empty() || times.len() != texts.len() {
        return Ok(Vec::new());
    }
    let texts: Vec<_> = texts.iter().map(Vec::as_slice).collect();
    Ok(normalize(times, &texts)
        .into_iter()
        .map(i64::from)
        .collect())
}

fn gather(units: &[u16], boundaries: impl Iterator<Item = i32>) -> Option<Vec<&[u16]>> {
    let mut offset = 0;
    let mut texts = Vec::with_capacity(boundaries.size_hint().0);
    for end in boundaries {
        let end = usize::try_from(end).ok()?;
        texts.push(units.get(offset..end)?);
        offset = end;
    }
    (offset == units.len()).then_some(texts)
}

fn native<'local>(
    env: &JNIEnv<'local>,
    times: &JLongArray<'local>,
    text: &JCharArray<'local>,
    ends: &JIntArray<'local>,
) -> Option<JIntArray<'local>> {
    let count = env.get_array_length(ends).ok()? as usize;
    let length = env.get_array_length(text).ok()? as usize;
    if count > MAX_CUES
        || length > MAX_TEXT
        || env.get_array_length(times).ok()? as usize != count * 2
    {
        return None;
    }
    let mut flat = vec![0; count * 2];
    let mut units = vec![0; length];
    let mut boundaries = vec![0; count];
    env.get_long_array_region(times, 0, &mut flat).ok()?;
    env.get_char_array_region(text, 0, &mut units).ok()?;
    env.get_int_array_region(ends, 0, &mut boundaries).ok()?;
    let texts = gather(&units, boundaries.into_iter())?;
    let output = normalize(flat.as_chunks::<2>().0, &texts);
    let out = env.new_int_array(output.len() as i32).ok()?;
    env.set_int_array_region(&out, 0, &output).ok()?;
    Some(out)
}

// SAFETY: JNI resolves this export to DesktopExternalCueOrder.normalizeNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopExternalCueOrder_normalizeNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    times: JLongArray<'local>,
    text: JCharArray<'local>,
    ends: JIntArray<'local>,
) -> jintArray {
    native(&env, &times, &text, &ends).map_or(std::ptr::null_mut(), JIntArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::{gather, normalize};
    #[test]
    fn keeps_first_identical_cue_and_preserves_equal_start_order() {
        let times = [[10, 12], [0, 4], [10, 11], [10, 12], [10, 12]];
        let texts: &[&[u16]] = &[&[0xd800], &[], &[0xd800], &[0xd800], &[0xdfff]];
        assert_eq!(normalize(&times, texts), [1, 0, 2, 4]);
    }
    #[test]
    fn rejects_malformed_text_offsets() {
        assert!(gather(&[65, 66], [1, 0, 2].into_iter()).is_none());
        assert!(gather(&[65, 66], [1, 3].into_iter()).is_none());
        assert!(gather(&[65, 66], [1].into_iter()).is_none());
    }
}

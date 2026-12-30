use jni::{
    JNIEnv,
    objects::{JByteArray, JClass, JIntArray, JLongArray},
    sys::jlongArray,
};
use std::collections::HashSet;

#[derive(Clone, Copy)]
struct Element<'a> {
    id: u32,
    content: &'a [u8],
    remaining: &'a [u8],
}

fn read_element(input: &[u8]) -> Option<Element<'_>> {
    let id_width = input.first()?.leading_zeros() as usize + 1;
    if id_width > 4 {
        return None;
    }
    let (id_bytes, rest) = input.split_at_checked(id_width)?;
    let id = id_bytes
        .iter()
        .fold(0u32, |value, &byte| value << 8 | u32::from(byte));
    let size_width = rest.first()?.leading_zeros() as usize + 1;
    if size_width > 8 {
        return None;
    }
    let (size_bytes, payload) = rest.split_at_checked(size_width)?;
    let size_mask = ((1u16 << (8 - size_width)) - 1) as u8;
    let mut size = u64::from(size_bytes[0] & size_mask);
    for &byte in &size_bytes[1..] {
        size = size << 8 | u64::from(byte);
    }
    if size == (1u64 << (7 * size_width)) - 1 || size > i32::MAX as u64 {
        return None;
    }
    let (content, remaining) = payload.split_at_checked(size as usize)?;
    Some(Element {
        id,
        content,
        remaining,
    })
}

fn children(mut input: &[u8]) -> impl Iterator<Item = Element<'_>> {
    std::iter::from_fn(move || {
        let element = read_element(input)?;
        input = element.remaining;
        Some(element)
    })
    .take(1_000_000)
}

fn unsigned(input: &[u8]) -> Option<i64> {
    if !(1..=8).contains(&input.len()) {
        return None;
    }
    Some(
        input
            .iter()
            .fold(0, |value, &byte| value << 8 | i64::from(byte)),
    )
}

fn decode_rows(input: &[u8], tracks: &[i32]) -> Option<Vec<i64>> {
    let root = read_element(input)?;
    if root.id != 0x1c53bb6b {
        return None;
    }
    let tracks: HashSet<_> = tracks.iter().copied().collect();
    let mut rows = Vec::new();
    let mut positions = Vec::new();
    for point in children(root.content).filter(|point| point.id == 0xbb) {
        let mut time = None;
        positions.clear();
        for child in children(point.content) {
            match child.id {
                0xb3 => time = unsigned(child.content),
                0xb7 => {
                    let mut track = None;
                    let mut duration = None;
                    for field in children(child.content) {
                        match field.id {
                            0xf7 => track = unsigned(field.content).map(|number| number as i32),
                            0xb2 => duration = unsigned(field.content),
                            _ => {}
                        }
                    }
                    if let Some(track) = track.filter(|track| tracks.contains(track)) {
                        positions.push((track, duration));
                    }
                }
                _ => {}
            }
        }
        if let Some(time) = time {
            for &(track, duration) in &positions {
                rows.extend([i64::from(track), time, duration.unwrap_or(-1)]);
            }
        }
    }
    Some(rows)
}

fn from_hex(input: &str) -> Option<Vec<u8>> {
    let (bytes, remainder) = input.as_bytes().as_chunks::<2>();
    if !remainder.is_empty() {
        return None;
    }
    bytes
        .iter()
        .map(|pair| {
            if !pair.iter().all(u8::is_ascii_hexdigit) {
                return None;
            }
            u8::from_str_radix(std::str::from_utf8(pair).ok()?, 16).ok()
        })
        .collect()
}

pub fn matroska_cue_rows_for_parity(raw: String, tracks: String) -> Result<Vec<i64>, String> {
    let tracks: Vec<i32> = tracks
        .split(',')
        .filter_map(|value| value.parse().ok())
        .collect();
    Ok(from_hex(&raw)
        .and_then(|bytes| decode_rows(&bytes, &tracks))
        .unwrap_or_else(|| vec![i64::MIN]))
}

fn native<'local>(
    env: &JNIEnv<'local>,
    bytes: &JByteArray<'local>,
    tracks: &JIntArray<'local>,
) -> Option<JLongArray<'local>> {
    let track_count = env.get_array_length(tracks).ok()?;
    if env.get_array_length(bytes).ok()? > 8 * 1024 * 1024 || track_count > 1024 {
        return None;
    }
    let input = env.convert_byte_array(bytes).ok()?;
    let mut track_numbers = vec![0; track_count as usize];
    env.get_int_array_region(tracks, 0, &mut track_numbers)
        .ok()?;
    let rows = decode_rows(&input, &track_numbers)?;
    let output = env.new_long_array(i32::try_from(rows.len()).ok()?).ok()?;
    env.set_long_array_region(&output, 0, &rows).ok()?;
    Some(output)
}

// SAFETY: JNI resolves this export to DesktopMatroskaCueRows.decodeNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopMatroskaCueRows_decodeNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bytes: JByteArray<'local>,
    tracks: JIntArray<'local>,
) -> jlongArray {
    native(&env, &bytes, &tracks).map_or(std::ptr::null_mut(), JLongArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::decode_rows;

    const CUES: &[u8] = &[
        0x1c, 0x53, 0xbb, 0x6b, 0x8d, 0xbb, 0x8b, 0xb7, 0x86, 0xf7, 0x81, 0x02, 0xb2, 0x81, 0x0a,
        0xb3, 0x81, 0x33,
    ];

    #[test]
    fn decodes_time_after_positions_and_filters_track() {
        assert_eq!(decode_rows(CUES, &[2]), Some(vec![2, 51, 10]));
        assert_eq!(decode_rows(CUES, &[1]), Some(Vec::new()));
    }
    #[test]
    fn rejects_incomplete_or_unknown_root_size() {
        assert!(decode_rows(&CUES[..CUES.len() - 1], &[2]).is_none());
        assert!(decode_rows(&[0x1c, 0x53, 0xbb, 0x6b, 0xff], &[2]).is_none());
    }
}

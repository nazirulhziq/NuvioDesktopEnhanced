use jni::{
    JNIEnv,
    objects::{JByteArray, JClass, JIntArray},
    sys::jintArray,
};
use memchr::memmem::Finder;

fn find_offsets(bytes: &[u8], marker: &[u8]) -> Vec<i32> {
    if marker.is_empty() || marker.len() > bytes.len() {
        return Vec::new();
    }
    if let [single] = marker {
        return memchr::memchr_iter(*single, bytes)
            .map(|at| at as i32)
            .collect();
    }
    let pattern = Finder::new(marker);
    let mut offsets = Vec::new();
    let mut start = 0;
    while let Some(offset) = pattern.find(&bytes[start..]) {
        let absolute = start + offset;
        offsets.push(absolute as i32);
        // Resume after the start so repeated marker prefixes can overlap.
        start = absolute + 1;
    }
    offsets
}

fn decode_hex(input: &str) -> Option<Vec<u8>> {
    fn digit(byte: u8) -> Option<u8> {
        match byte {
            b'0'..=b'9' => Some(byte - b'0'),
            b'a'..=b'f' => Some(10 + byte - b'a'),
            b'A'..=b'F' => Some(10 + byte - b'A'),
            _ => None,
        }
    }
    let (pairs, trailing) = input.as_bytes().as_chunks::<2>();
    if !trailing.is_empty() {
        return None;
    }
    pairs
        .iter()
        .map(|&[high, low]| Some((digit(high)? << 4) | digit(low)?))
        .collect()
}

pub fn matroska_marker_offsets_for_parity(
    encoded_bytes: String,
    encoded_marker: String,
) -> Result<Vec<i64>, String> {
    let Some(bytes) = decode_hex(&encoded_bytes) else {
        return Ok(Vec::new());
    };
    let Some(marker) = decode_hex(&encoded_marker) else {
        return Ok(Vec::new());
    };
    Ok(find_offsets(&bytes, &marker)
        .into_iter()
        .map(i64::from)
        .collect())
}

fn scan<'local>(
    env: &JNIEnv<'local>,
    bytes: &JByteArray<'local>,
    marker: &JByteArray<'local>,
) -> Option<JIntArray<'local>> {
    if env.get_array_length(bytes).ok()? > 4 * 1024 * 1024 || env.get_array_length(marker).ok()? > 8
    {
        return None;
    }
    let bytes = env.convert_byte_array(bytes).ok()?;
    let marker = env.convert_byte_array(marker).ok()?;
    let offsets = find_offsets(&bytes, &marker);
    let result = env.new_int_array(i32::try_from(offsets.len()).ok()?).ok()?;
    env.set_int_array_region(&result, 0, &offsets).ok()?;
    Some(result)
}

// SAFETY: JNI resolves this symbol to DesktopMatroskaMarker.searchNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopMatroskaMarker_searchNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bytes: JByteArray<'local>,
    marker: JByteArray<'local>,
) -> jintArray {
    scan(&env, &bytes, &marker).map_or(std::ptr::null_mut(), JIntArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::find_offsets;

    #[test]
    fn reports_overlaps_and_a_marker_at_the_end() {
        assert_eq!(find_offsets(b"aaaa", b"aa"), [0, 1, 2]);
        assert_eq!(find_offsets(&[255, 1, 2, 3], &[2, 3]), [2]);
    }

    #[test]
    fn reports_no_offsets_for_empty_or_oversized_markers() {
        assert!(find_offsets(b"abc", b"").is_empty());
        assert!(find_offsets(b"ab", b"abc").is_empty());
    }
}

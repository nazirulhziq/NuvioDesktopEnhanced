use jni::{
    JNIEnv,
    objects::{JByteArray, JClass, JIntArray},
    sys::jintArray,
};

#[path = "../../shared/matroska_ebml.rs"]
mod ebml;
use ebml::{children, from_hex, read_element, unsigned};

fn read_track_rows(bytes: &[u8]) -> Vec<i32> {
    let Some(root) = read_element(bytes).filter(|root| root.id == 0x1654AE6B) else {
        return Vec::new();
    };
    let mut rows = Vec::new();
    for track in children(root.content).filter(|track| track.id == 0xAE) {
        let mut number = None;
        let mut kind = None;
        let mut strings = [None; 4];
        let mut flags = [true, false, false, false, false, false];
        for field in children(track.content) {
            match field.id {
                0xD7 => number = unsigned(field.content),
                0x83 => kind = unsigned(field.content),
                0x536E => strings[0] = Some(field.content),
                0x22B59C => strings[1] = Some(field.content),
                0x22B59D => strings[2] = Some(field.content),
                0x86 => strings[3] = Some(field.content),
                0x88 => flags[0] = unsigned(field.content) != Some(0),
                0x55AA => flags[1] = unsigned(field.content) == Some(1),
                0x55AB => flags[2] = unsigned(field.content) == Some(1),
                0x55AC => flags[3] = unsigned(field.content) == Some(1),
                0x55AD => flags[4] = unsigned(field.content) == Some(1),
                0x55AF => flags[5] = unsigned(field.content) == Some(1),
                _ => {}
            }
        }
        if let (Some(track_number), Some(17)) = (number, kind) {
            rows.push(track_number as i32);
            let bits = flags
                .into_iter()
                .enumerate()
                .fold(0, |bits, (bit, flag)| bits | (i32::from(flag) << bit));
            rows.push(bits);
            for text in strings {
                if let Some(text) = text {
                    // Each string is borrowed from the original byte slice, including empty fields.
                    let start = text.as_ptr() as usize - bytes.as_ptr() as usize;
                    rows.extend([start as i32, text.len() as i32]);
                } else {
                    rows.extend([-1, 0]);
                }
            }
        }
    }
    rows
}

pub fn matroska_track_rows_for_parity(raw: String, ignored: String) -> Result<Vec<i64>, String> {
    if !ignored.is_empty() {
        return Ok(Vec::new());
    }
    Ok(from_hex(&raw).map_or_else(Vec::new, |bytes| {
        read_track_rows(&bytes).into_iter().map(i64::from).collect()
    }))
}

fn native<'local>(env: &JNIEnv<'local>, bytes: &JByteArray<'local>) -> Option<JIntArray<'local>> {
    if env.get_array_length(bytes).ok()? > 4 * 1024 * 1024 {
        return None;
    }
    let bytes = env.convert_byte_array(bytes).ok()?;
    let rows = read_track_rows(&bytes);
    let output = env.new_int_array(i32::try_from(rows.len()).ok()?).ok()?;
    env.set_int_array_region(&output, 0, &rows).ok()?;
    Some(output)
}

// SAFETY: JNI resolves this export to DesktopMatroskaTrackRows.readNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopMatroskaTrackRows_readNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bytes: JByteArray<'local>,
) -> jintArray {
    native(&env, &bytes).map_or(std::ptr::null_mut(), JIntArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::{from_hex, read_track_rows};

    #[test]
    fn returns_raw_string_ranges_and_defaults() {
        let bytes = from_hex("1654ae6b8dae8bd78101838111536e82656e").expect("test fixture hex");
        assert_eq!(read_track_rows(&bytes), [1, 1, 16, 2, -1, 0, -1, 0, -1, 0]);
        assert!(read_track_rows(&bytes[..bytes.len() - 1]).is_empty());
    }

    #[test]
    fn ignores_audio_entries() {
        let audio = from_hex("1654ae6b88ae86d78101838102").expect("test fixture hex");
        assert!(read_track_rows(&audio).is_empty());
    }
}

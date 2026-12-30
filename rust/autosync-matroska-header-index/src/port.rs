use jni::{
    JNIEnv,
    objects::{JByteArray, JClass, JLongArray},
    sys::{jboolean, jlongArray},
};
use std::collections::HashSet;

#[path = "../../shared/matroska_ebml.rs"]
mod ebml;
use ebml::{children, from_hex, read_element, unsigned};

const SEEK_HEAD: u32 = 0x114D9B74;
const INFO: u32 = 0x1549A966;
const DEFAULT_SCALE_NS: i64 = 1_000_000;

fn seek_positions(bytes: &[u8]) -> Vec<i64> {
    let Some(root) = read_element(bytes).filter(|root| root.id == SEEK_HEAD) else {
        return Vec::new();
    };
    let mut positions = Vec::new();
    let mut found = HashSet::new();
    for seek in children(root.content).filter(|seek| seek.id == 0x4DBB) {
        let mut target = None;
        let mut position = None;
        for field in children(seek.content) {
            match field.id {
                0x53AB => target = unsigned(field.content).filter(|_| field.content.len() <= 4),
                0x53AC => position = unsigned(field.content),
                _ => {}
            }
        }
        if let (Some(id), Some(offset)) = (target, position)
            && found.insert(id)
        {
            positions.extend([id, offset]);
        }
    }
    positions
}

fn timestamp_scale(bytes: &[u8]) -> i64 {
    let Some(root) = read_element(bytes).filter(|root| root.id == INFO) else {
        return DEFAULT_SCALE_NS;
    };
    children(root.content)
        .filter(|field| field.id == 0x2AD7B1)
        .filter_map(|field| unsigned(field.content).filter(|&value| value > 0))
        .last()
        .unwrap_or(DEFAULT_SCALE_NS)
}

pub fn matroska_header_index_for_parity(raw: String, mode: String) -> Result<Vec<i64>, String> {
    let Some(input) = from_hex(&raw) else {
        return Ok(Vec::new());
    };
    Ok(match mode.as_str() {
        "seek" => seek_positions(&input),
        "scale" => vec![timestamp_scale(&input)],
        _ => Vec::new(),
    })
}

fn native<'local>(
    env: &JNIEnv<'local>,
    bytes: &JByteArray<'local>,
    seek: bool,
) -> Option<JLongArray<'local>> {
    if env.get_array_length(bytes).ok()? > 1024 * 1024 {
        return None;
    }
    let bytes = env.convert_byte_array(bytes).ok()?;
    let result = if seek {
        seek_positions(&bytes)
    } else {
        vec![timestamp_scale(&bytes)]
    };
    let output = env.new_long_array(i32::try_from(result.len()).ok()?).ok()?;
    env.set_long_array_region(&output, 0, &result).ok()?;
    Some(output)
}

// SAFETY: JNI resolves this export to DesktopMatroskaHeaderIndex.readNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopMatroskaHeaderIndex_readNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bytes: JByteArray<'local>,
    seek: jboolean,
) -> jlongArray {
    native(&env, &bytes, seek != 0).map_or(std::ptr::null_mut(), JLongArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::{from_hex, seek_positions, timestamp_scale};

    #[test]
    fn seek_uses_first_offset_for_repeated_target() {
        let raw = "114d9b74964dbb8853ab81ff53ac81034dbb8853ab81ff53ac8109";
        let data = from_hex(raw).expect("test fixture hex");
        assert_eq!(seek_positions(&data), [255, 3]);
        assert!(seek_positions(&data[..data.len() - 1]).is_empty());
    }

    #[test]
    fn timestamp_scale_keeps_last_positive_value() {
        let raw = "1549a9668f2ad7b181052ad7b181072ad7b18100";
        let data = from_hex(raw).expect("test fixture hex");
        assert_eq!(timestamp_scale(&data), 7);
        assert_eq!(timestamp_scale(&[]), 1_000_000);
    }
}

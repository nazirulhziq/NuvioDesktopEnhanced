use jni::{
    JNIEnv,
    objects::{JByteArray, JClass, JIntArray},
    sys::jintArray,
};

fn from_hex(value: &str) -> Option<Vec<u8>> {
    let (pairs, rest) = value.as_bytes().as_chunks::<2>();
    if !rest.is_empty() {
        return None;
    }
    pairs
        .iter()
        .map(|pair| {
            let hi = char::from(pair[0]).to_digit(16)?;
            let lo = char::from(pair[1]).to_digit(16)?;
            Some((hi * 16 + lo) as u8)
        })
        .collect()
}

const SAMPLE_LIMIT: usize = 4096;

fn resembles_utf8(data: &[u8]) -> bool {
    let mut tail = data;
    while let Some((&byte, rest)) = tail.split_first() {
        let width = match byte {
            0..=0x7f => 0,
            0xc2..=0xdf => 1,
            0xe0..=0xef => 2,
            0xf0..=0xf4 => 3,
            _ => return false,
        };
        let Some((continuations, next)) = rest.split_at_checked(width) else {
            return false;
        };
        if continuations.iter().any(|byte| byte & 0xc0 != 0x80) {
            return false;
        }
        tail = next;
    }
    true
}

fn koi8_vowel(b: u8) -> bool {
    matches!(b, 0xcf | 0xc1 | 0xc5 | 0xc9 | 0xd5 | 0xdf)
}

fn basic_russian_vowel(b: u8) -> bool {
    matches!(b, 0xee | 0xe0 | 0xe5 | 0xe8 | 0xff | 0xfb)
}

fn prefers_koi8(data: &[u8]) -> bool {
    let sample = &data[..data.len().min(SAMPLE_LIMIT)];
    let koi = sample.iter().filter(|&&byte| koi8_vowel(byte)).count();
    koi >= 3
        && koi
            > sample
                .iter()
                .filter(|&&byte| basic_russian_vowel(byte))
                .count()
}

#[derive(Default)]
struct Sample {
    start: usize,
    length: usize,
    ascii_letters: i32,
    non_ascii: i32,
    longest_high_run: i32,
    hiragana: i32,
    big5_trails: i32,
    thai: i32,
    hebrew: i32,
    arabic: i32,
    russian: i32,
    koi8: i32,
    greek: i32,
    c0_to_df: i32,
    turkish: i32,
    central_european: i32,
    vietnamese: i32,
}

fn sample_bytes(data: &[u8]) -> Vec<i32> {
    let start = data
        .iter()
        .position(|&b| b >= 0x80)
        .map_or(data.len(), |i| i.saturating_sub(100));
    let sample = &data[start..][..(data.len() - start).min(SAMPLE_LIMIT)];
    let mut stats = Sample {
        start,
        length: sample.len(),
        ..Sample::default()
    };
    let mut high_run = 0;
    let mut next_hiragana = 0;
    let mut next_big5 = 0;
    for (index, &byte) in sample.iter().enumerate() {
        let next = sample.get(index + 1).copied().unwrap_or(0);
        stats.ascii_letters += i32::from(byte.is_ascii_alphabetic());
        if byte >= 0x80 {
            stats.non_ascii += 1;
            high_run += 1;
            stats.longest_high_run = stats.longest_high_run.max(high_run);
        } else {
            high_run = 0;
        }
        if index >= next_hiragana && byte == 0x82 && (0x9f..=0xf1).contains(&next) {
            stats.hiragana += 1;
            next_hiragana = index + 2;
        }
        if index >= next_big5 && (0xa1..=0xf9).contains(&byte) && (0x40..=0x7e).contains(&next) {
            stats.big5_trails += 1;
            next_big5 = index + 2;
        }
        stats.thai += i32::from((0xa1..=0xbf).contains(&byte));
        stats.hebrew += i32::from((0xe0..=0xfa).contains(&byte));
        stats.c0_to_df += i32::from((0xc0..=0xdf).contains(&byte));
        stats.arabic += i32::from(byte == 0xc7 && next == 0xe1);
        stats.russian += i32::from(basic_russian_vowel(byte) || matches!(byte, 0xf3 | 0xfd | 0xfe));
        stats.koi8 += i32::from(koi8_vowel(byte));
        stats.greek += i32::from(matches!(
            byte,
            0xe1 | 0xef
                | 0xe5
                | 0xe7
                | 0xfd
                | 0xfe
                | 0xe9
                | 0xf5
                | 0xf9
                | 0xdc
                | 0xdd
                | 0xde
                | 0xdf
                | 0xfa
                | 0xfb
                | 0xfc
        ));
        stats.turkish += i32::from(matches!(byte, 0xf0 | 0xfe | 0xfd | 0xd0 | 0xde | 0xdd));
        stats.central_european += i32::from(matches!(
            byte,
            0xb9 | 0xb3
                | 0x9c
                | 0x9f
                | 0x9a
                | 0x9e
                | 0x8c
                | 0x8f
                | 0x8a
                | 0x8e
                | 0x8d
                | 0x9d
                | 0xcf
                | 0xef
                | 0xbe
        ));
        stats.vietnamese += i32::from(matches!(byte, 0xcc | 0xd2 | 0xf2 | 0xf5));
    }
    vec![
        stats.start as i32,
        stats.length as i32,
        stats.ascii_letters,
        stats.non_ascii,
        stats.longest_high_run,
        stats.hiragana,
        stats.big5_trails,
        stats.thai,
        stats.hebrew,
        stats.arabic,
        stats.russian,
        stats.koi8,
        stats.greek,
        stats.c0_to_df,
        stats.turkish,
        stats.central_european,
        stats.vietnamese,
    ]
}

fn scan(data: &[u8], mode: i32) -> Option<Vec<i32>> {
    match mode {
        0 => Some(vec![i32::from(resembles_utf8(data))]),
        1 => Some(vec![i32::from(prefers_koi8(data))]),
        2 => Some(sample_bytes(data)),
        _ => None,
    }
}

pub fn subtitle_charset_scan_for_parity(raw: String, mode: String) -> Result<Vec<i64>, String> {
    let mode = match mode.as_str() {
        "utf8" => 0,
        "koi8" => 1,
        "sample" => 2,
        _ => return Ok(Vec::new()),
    };
    Ok(from_hex(&raw)
        .and_then(|bytes| scan(&bytes, mode))
        .map(|row| row.into_iter().map(i64::from).collect())
        .unwrap_or_default())
}

fn native<'local>(
    env: &JNIEnv<'local>,
    bytes: &JByteArray<'local>,
    offset: i32,
    length: i32,
    mode: i32,
) -> Option<JIntArray<'local>> {
    let size = env.get_array_length(bytes).ok()?;
    if offset < 0 || !(0..=4 * 1024 * 1024).contains(&length) || offset > size - length {
        return None;
    }
    let length = if mode == 1 {
        length.min(SAMPLE_LIMIT as i32)
    } else {
        length
    };
    let mut data = vec![0u8; length as usize];
    let signed = {
        // SAFETY: i8 and u8 accept all byte values and have the same size and alignment.
        // The region is borrowed once, within the lifetime of the owned byte vector.
        unsafe { std::slice::from_raw_parts_mut(data.as_mut_ptr().cast::<i8>(), data.len()) }
    };

    env.get_byte_array_region(bytes, offset, signed).ok()?;
    let packed = scan(&data, mode)?;
    let output = env.new_int_array(i32::try_from(packed.len()).ok()?).ok()?;
    env.set_int_array_region(&output, 0, &packed).ok()?;
    Some(output)
}

// SAFETY: JNI resolves this export to DesktopSubtitleCharsetScan.scanNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopSubtitleCharsetScan_scanNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bytes: JByteArray<'local>,
    offset: i32,
    length: i32,
    mode: i32,
) -> jintArray {
    native(&env, &bytes, offset, length, mode).map_or(std::ptr::null_mut(), JIntArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::{prefers_koi8, resembles_utf8, sample_bytes};

    #[test]
    fn retains_the_old_structural_utf8_acceptance_rules() {
        assert!(resembles_utf8(&[0xe0, 0x80, 0x80]));
        assert!(!resembles_utf8(&[0xe1, 0x80]));
        assert!(!resembles_utf8(&[0xc0, 0x80]));
    }

    #[test]
    fn reads_the_legacy_koi8_and_big5_indicators() {
        assert!(prefers_koi8(&[0xc1, 0xc5, 0xcf]));
        assert_eq!(sample_bytes(&[0xa1, 0x40, 0xa1, 0x41])[6], 2);
    }
}

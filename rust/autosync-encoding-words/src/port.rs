use jni::{
    JNIEnv,
    objects::{JCharArray, JClass, JLongArray},
    sys::jlong,
};

const LETTER_WORDS: usize = 1024;
const MAX_UNITS: usize = 4_000_000;

fn allowed(unit: u16) -> bool {
    (0x00e0..=0x00fa).contains(&unit)
        || u8::try_from(unit).is_ok_and(|byte| b"<i></i>-.,!?:'\"<>/\\_()".contains(&byte))
}

fn count_words(text: &[u16], is_letter: impl Fn(u16) -> bool) -> (i32, i32) {
    let mut words = 0;
    let mut likely = 0;
    for word in text.split(|&unit| matches!(unit, 9..=13 | 32)) {
        if word.len() < 2 || !word.iter().copied().any(&is_letter) {
            continue;
        }
        words += 1;
        if word.iter().copied().all(allowed) {
            likely += 1;
        }
    }
    (words, likely)
}

pub fn subtitle_encoding_words_for_parity(
    text: String,
    letters: String,
) -> Result<Vec<i64>, String> {
    let text: Vec<_> = text.encode_utf16().collect();
    let letters: std::collections::HashSet<_> = letters.encode_utf16().collect();
    let (total, likely) = count_words(&text, |unit| letters.contains(&unit));
    Ok(vec![i64::from(total), i64::from(likely)])
}

fn count_native(env: &JNIEnv<'_>, text: &JCharArray<'_>, letters: &JLongArray<'_>) -> Option<i64> {
    let length = env.get_array_length(text).ok()? as usize;
    if length > MAX_UNITS || env.get_array_length(letters).ok()? as usize != LETTER_WORDS {
        return None;
    }
    let mut units = vec![0; length];
    let mut table = [0i64; LETTER_WORDS];
    env.get_char_array_region(text, 0, &mut units).ok()?;
    env.get_long_array_region(letters, 0, &mut table).ok()?;
    let (words, likely) = count_words(&units, |unit| {
        let unit = usize::from(unit);
        table[unit / 64] & (1 << (unit % 64)) != 0
    });
    Some((i64::from(words) << 32) | i64::from(likely))
}

// SAFETY: JNI resolves this export to DesktopSubtitleEncodingWords.countNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopSubtitleEncodingWords_countNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    text: JCharArray<'local>,
    letters: JLongArray<'local>,
) -> jlong {
    count_native(&env, &text, &letters).unwrap_or(-1)
}

#[cfg(test)]
mod tests {
    use super::count_words;

    #[test]
    fn uses_ascii_whitespace_but_the_supplied_letter_classification() {
        let units: Vec<_> = "éé\u{a0}éé\téé\u{b}123 ascii 中文".encode_utf16().collect();
        let (words, likely) = count_words(&units, |unit| {
            "éascii中文".encode_utf16().any(|c| c == unit)
        });
        assert_eq!((words, likely), (4, 1));
    }

    #[test]
    fn counts_only_words_with_at_least_two_utf16_units() {
        let units: Vec<_> = "à ÷÷ i! àà".encode_utf16().collect();
        assert_eq!(
            count_words(&units, |unit| [224, 105].contains(&unit)),
            (2, 2)
        );
    }
}

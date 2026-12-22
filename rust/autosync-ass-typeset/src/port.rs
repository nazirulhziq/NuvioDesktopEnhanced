use jni::{
    JNIEnv,
    objects::{JBooleanArray, JCharArray, JClass, JIntArray},
    sys::jbooleanArray,
};

fn strip_ascii<'a>(text: &'a [u16], pattern: &[u8]) -> Option<&'a [u16]> {
    let (head, rest) = text.split_at_checked(pattern.len())?;
    head.iter()
        .copied()
        .eq(pattern.iter().copied().map(u16::from))
        .then_some(rest)
}

fn first_ascii(text: &[u16]) -> Option<u8> {
    text.first().and_then(|&unit| u8::try_from(unit).ok())
}

fn has_digit(text: &[u16]) -> bool {
    matches!(first_ascii(text), Some(b'0'..=b'9'))
}

fn contains_tag(text: &[u16]) -> bool {
    for (index, &unit) in text.iter().enumerate() {
        if unit != u16::from(b'\\') {
            continue;
        }
        let tail = &text[index + 1..];
        match first_ascii(tail) {
            Some(b'k' | b'K') => {
                let rest = &tail[1..];
                let skip = usize::from(matches!(first_ascii(rest), Some(b'f' | b'o')));
                if has_digit(&rest[skip..]) {
                    return true;
                }
            }
            Some(b'f') => {
                if let Some(rest) = strip_ascii(tail, b"fr") {
                    let axis = usize::from(matches!(first_ascii(rest), Some(b'x' | b'y' | b'z')));
                    let rest = &rest[axis..];
                    let sign = usize::from(first_ascii(rest) == Some(b'-'));
                    if has_digit(&rest[sign..]) {
                        return true;
                    }
                }
                if strip_ascii(tail, b"fa")
                    .is_some_and(|rest| matches!(first_ascii(rest), Some(b'x' | b'y')))
                {
                    return true;
                }
            }
            Some(b'p') if matches!(first_ascii(&tail[1..]), Some(b'1'..=b'9')) => return true,
            Some(b'p' | b'm' | b'o' | b'c' | b'i' | b't') => {
                for name in [b"pos".as_slice(), b"move", b"org", b"clip", b"iclip", b"t"] {
                    if let Some(rest) = strip_ascii(tail, name) {
                        // Java Regex \s matches ASCII space and the controls 09 through 0D.
                        if rest.iter().copied().find(|u| !matches!(u, 9..=13 | 32))
                            == Some(u16::from(b'('))
                        {
                            return true;
                        }
                    }
                }
            }
            _ => {}
        }
    }
    false
}

pub fn ass_typeset_for_parity(text: String) -> Result<bool, String> {
    Ok(contains_tag(&text.encode_utf16().collect::<Vec<_>>()))
}

fn scan<'local>(
    env: &JNIEnv<'local>,
    text: &JCharArray<'local>,
    ends: &JIntArray<'local>,
) -> Option<JBooleanArray<'local>> {
    let len = env.get_array_length(text).ok()? as usize;
    let count = env.get_array_length(ends).ok()? as usize;
    if len > 4_000_000 || count > 100_000 {
        return None;
    }
    let mut units = vec![0; len];
    let mut offsets = vec![0; count];
    env.get_char_array_region(text, 0, &mut units).ok()?;
    env.get_int_array_region(ends, 0, &mut offsets).ok()?;
    let mut output = Vec::with_capacity(count);
    let mut start = 0;
    for end in offsets {
        let end = usize::try_from(end).ok()?;
        output.push(u8::from(contains_tag(units.get(start..end)?)));
        start = end;
    }
    if start != len {
        return None;
    }
    let result = env.new_boolean_array(count as i32).ok()?;
    env.set_boolean_array_region(&result, 0, &output).ok()?;
    Some(result)
}

// SAFETY: JNI resolves this unique export to DesktopAssTypeset.scanNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopAssTypeset_scanNative<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    text: JCharArray<'local>,
    ends: JIntArray<'local>,
) -> jbooleanArray {
    scan(&env, &text, &ends).map_or(std::ptr::null_mut(), JBooleanArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::contains_tag;
    #[test]
    fn preserves_ascii_regex_boundaries() {
        let scan = |text: &str| contains_tag(&text.encode_utf16().collect::<Vec<_>>());
        assert!(scan(r"\frx-1"));
        assert!(scan("\\org\u{b}("));
        assert!(!scan("\\org\u{a0}("));
        assert!(!scan("\\kf\u{661}"));
    }
    #[test]
    fn matches_among_any_utf16_units() {
        assert!(contains_tag(&[0xd800, 92, 75, 111, 57, 0xdfff]));
        assert!(!contains_tag(&[0xd800, 92, 75, 111, 0xdfff]));
    }
}

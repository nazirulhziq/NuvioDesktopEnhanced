use jni::{
    JNIEnv,
    objects::{JCharArray, JClass},
    sys::jcharArray,
};

const AMP: u16 = b'&' as u16;
const ENTITY_SCAN_LIMIT: usize = 10;

// The non-ASCII decimal digit runs accepted by JVM Character.digit for a
// single UTF-16 code unit. Fullwidth Latin letters are handled separately.
const DECIMAL_ZEROES: [u16; 36] = [
    0x0660, 0x06F0, 0x07C0, 0x0966, 0x09E6, 0x0A66, 0x0AE6, 0x0B66, 0x0BE6, 0x0C66, 0x0CE6, 0x0D66,
    0x0DE6, 0x0E50, 0x0ED0, 0x0F20, 0x1040, 0x1090, 0x17E0, 0x1810, 0x1946, 0x19D0, 0x1A80, 0x1A90,
    0x1B50, 0x1BB0, 0x1C40, 0x1C50, 0xA620, 0xA8D0, 0xA900, 0xA9D0, 0xA9F0, 0xAA50, 0xABF0, 0xFF10,
];

/// Adapter for parity tools, which exchange JVM List<Int> rather than char arrays.
pub fn decode_xml_entity_units(value: Vec<i64>) -> Result<Vec<i64>, String> {
    let code_units: Vec<u16> = value.into_iter().map(|unit| unit as u16).collect();
    Ok(decode(&code_units).into_iter().map(i64::from).collect())
}

pub fn decode(mut remaining: &[u16]) -> Vec<u16> {
    let mut output = Vec::with_capacity(remaining.len());
    while let Some(ampersand) = remaining.iter().position(|&unit| unit == AMP) {
        output.extend_from_slice(&remaining[..ampersand]);
        remaining = &remaining[ampersand + 1..];
        let limit = remaining.len().min(ENTITY_SCAN_LIMIT);
        let end = remaining[..limit]
            .iter()
            .position(|&unit| unit == u16::from(b';'));
        if let Some(end) = end
            && let Some(decoded) = entity_code_point(&remaining[..end])
        {
            if decoded <= 0xFFFF {
                output.push(decoded as u16);
            } else {
                let pair = decoded - 0x10000;
                output.push(0xD800 + (pair >> 10) as u16);
                output.push(0xDC00 + (pair & 0x3FF) as u16);
            }
            remaining = &remaining[end + 1..];
            continue;
        }
        output.push(AMP);
    }
    output.extend_from_slice(remaining);
    output
}

fn entity_code_point(entity: &[u16]) -> Option<u32> {
    if let Some(units) = entity.strip_prefix(&[u16::from(b'#')]) {
        let (radix, digits) = match units.split_first() {
            Some((&(0x78 | 0x58), digits)) => (16, digits),
            _ => (10, units),
        };
        return numeric_code_point(digits, radix);
    }
    let mut ascii = [0; ENTITY_SCAN_LIMIT - 1];
    for (i, &unit) in entity.iter().enumerate() {
        ascii[i] = u8::try_from(unit).ok()?;
    }
    let decoded = match &ascii[..entity.len()] {
        b"amp" => b'&',
        b"lt" => b'<',
        b"gt" => b'>',
        b"quot" => b'"',
        b"apos" => b'\'',
        _ => return None,
    };
    Some(u32::from(decoded))
}

fn numeric_code_point(units: &[u16], radix: u32) -> Option<u32> {
    let (negative, digits) = match units.split_first()? {
        (&0x2D, digits) => (true, digits),
        (&0x2B, digits) => (false, digits),
        _ => (false, units),
    };
    if digits.is_empty() {
        return None;
    }
    let value = digits
        .iter()
        .try_fold(0, |value, &unit| Some(value * radix + digit(unit, radix)?))?;
    ((value == 0 || !negative) && value <= 0x10FFFF).then_some(value)
}

pub fn digit(unit: u16, radix: u32) -> Option<u32> {
    let value = match unit {
        0x30..=0x39 => unit - 0x30,
        0x41..=0x46 => unit - 0x41 + 10,
        0x61..=0x66 => unit - 0x61 + 10,
        0xFF21..=0xFF26 => unit - 0xFF21 + 10,
        0xFF41..=0xFF46 => unit - 0xFF41 + 10,
        _ => {
            let index = DECIMAL_ZEROES.partition_point(|&zero| zero <= unit);
            let digit = unit - *DECIMAL_ZEROES.get(index.checked_sub(1)?)?;
            return (digit < 10).then_some(u32::from(digit));
        }
    };
    let value = u32::from(value);
    (value < radix).then_some(value)
}

// SAFETY: this exported name is reserved for this class's static JNI method.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_livetv_xmltv_DesktopXmltvDecoder_decodeNative(
    env: JNIEnv<'_>,
    _class: JClass<'_>,
    input: JCharArray<'_>,
) -> jcharArray {
    native_decode(&env, &input).map_or(std::ptr::null_mut(), JCharArray::into_raw)
}

fn native_decode<'local>(
    env: &JNIEnv<'local>,
    input: &JCharArray<'_>,
) -> jni::errors::Result<JCharArray<'local>> {
    let length = env.get_array_length(input)?;
    let mut input_units = vec![0; length as usize];
    env.get_char_array_region(input, 0, &mut input_units)?;
    let output_units = decode(&input_units);
    let output = env.new_char_array(output_units.len() as i32)?;
    env.set_char_array_region(&output, 0, &output_units)?;
    Ok(output)
}

#[cfg(test)]
mod tests {
    use super::decode;

    fn units(value: &str) -> Vec<u16> {
        value.encode_utf16().collect()
    }

    #[test]
    fn decodes_entities_once_and_preserves_unknown_or_long_entities() {
        assert_eq!(
            decode(&units("&amp;amp; &bogus; &#00000033; &#000000033;")),
            units("&amp; &bogus; ! &#000000033;")
        );
        assert_eq!(
            decode(&units("&&amp; &#-0;&#x+0; &#-1;")),
            units("&& \0\0 &#-1;")
        );
    }

    #[test]
    fn preserves_code_units_including_surrogates_and_supports_unicode_digits() {
        assert_eq!(decode(&units("&#xD800;&#xDC00;")), vec![0xD800, 0xDC00]);
        assert_eq!(decode(&[0xD800, 0x78, 0xDC00]), vec![0xD800, 0x78, 0xDC00]);
        assert_eq!(decode(&units("&#٣٣; &#xＦＦ; &#x1F600;")), units("! ÿ 😀"));
        assert_eq!(decode(&units("&#x066A; &#x٪;")), units("٪ &#x٪;"));
    }

    #[test]
    fn handles_dense_literal_ampersands() {
        let prefix = "A & B ".repeat(40_000);
        assert_eq!(
            decode(&units(&format!("{prefix}&amp;"))),
            units(&format!("{prefix}&"))
        );
    }
}

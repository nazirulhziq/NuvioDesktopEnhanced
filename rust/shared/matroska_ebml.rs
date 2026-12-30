#[derive(Clone, Copy)]
pub(crate) struct Element<'a> {
    pub(crate) id: u32,
    pub(crate) content: &'a [u8],
    remaining: &'a [u8],
}

pub(crate) fn read_element(input: &[u8]) -> Option<Element<'_>> {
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

pub(crate) fn children(mut input: &[u8]) -> impl Iterator<Item = Element<'_>> {
    std::iter::from_fn(move || {
        let element = read_element(input)?;
        input = element.remaining;
        Some(element)
    })
    .take(1_000_000)
}

pub(crate) fn unsigned(input: &[u8]) -> Option<i64> {
    if !(1..=8).contains(&input.len()) {
        return None;
    }
    Some(
        input
            .iter()
            .fold(0, |value, &byte| value << 8 | i64::from(byte)),
    )
}

pub(crate) fn from_hex(input: &str) -> Option<Vec<u8>> {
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

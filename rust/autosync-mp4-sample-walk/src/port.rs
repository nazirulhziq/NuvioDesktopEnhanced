use jni::{
    JNIEnv,
    objects::{JByteArray, JClass, JIntArray, JLongArray},
    sys::jlongArray,
};

struct Reader<'a>(&'a [u8]);
impl<'a> Reader<'a> {
    fn take(&mut self, width: usize) -> Option<&'a [u8]> {
        let (value, rest) = self.0.split_at_checked(width)?;
        self.0 = rest;
        Some(value)
    }

    fn int(&mut self) -> Option<i32> {
        Some(i32::from_be_bytes(self.take(4)?.try_into().ok()?))
    }

    fn nonnegative(&mut self) -> Option<i32> {
        self.int().filter(|&value| value >= 0)
    }
}

enum SizeReader<'a> {
    Fixed(i32),
    Int(Reader<'a>),
    Compact {
        data: Reader<'a>,
        width: i32,
        low: Option<u8>,
    },
}

impl SizeReader<'_> {
    fn next_size(&mut self) -> Option<i32> {
        match self {
            Self::Fixed(size) => Some(*size),
            Self::Int(data) => data.nonnegative(),
            Self::Compact { data, width, low } => match width {
                8 => Some(i32::from(data.take(1)?[0])),
                16 => Some(i32::from(u16::from_be_bytes(
                    data.take(2)?.try_into().ok()?,
                ))),
                _ => {
                    if let Some(value) = low.take() {
                        return Some(i32::from(value));
                    }
                    let byte = data.take(1)?[0];
                    *low = Some(byte & 15);
                    Some(i32::from(byte >> 4))
                }
            },
        }
    }
}

fn sample_sizes<'a>(mut data: Reader<'a>, compact: bool) -> Option<(i32, SizeReader<'a>)> {
    let width_or_size = data.nonnegative()?;
    let count = data.nonnegative()?;
    let sizes = if compact {
        SizeReader::Compact {
            data,
            width: width_or_size & 255,
            low: None,
        }
    } else if width_or_size == 0 {
        SizeReader::Int(data)
    } else {
        SizeReader::Fixed(width_or_size)
    };
    Some((count, sizes))
}

struct Chunks<'a> {
    offsets: Reader<'a>,
    changes: Reader<'a>,
    long_offsets: bool,
    count: i32,
    index: i32,
    changes_left: i32,
    next_change: i32,
    size: i32,
}

impl<'a> Chunks<'a> {
    fn new(mut changes: Reader<'a>, mut offsets: Reader<'a>, long_offsets: bool) -> Option<Self> {
        let count = offsets.nonnegative()?;
        let changes_left = changes.nonnegative()?;
        if changes.int()? != 1 {
            return None;
        }
        Some(Self {
            offsets,
            changes,
            long_offsets,
            count,
            index: 0,
            changes_left,
            next_change: 0,
            size: 0,
        })
    }

    fn advance(&mut self) -> Option<Option<i32>> {
        if self.index == self.count {
            return Some(None);
        }
        if self.long_offsets {
            let offset = u64::from_be_bytes(self.offsets.take(8)?.try_into().ok()?);
            if offset > i64::MAX as u64 {
                return None;
            }
        } else {
            self.offsets.take(4)?;
        }
        if self.index == self.next_change {
            self.size = self.changes.nonnegative()?;
            self.changes.take(4)?;
            self.changes_left -= 1;
            self.next_change = if self.changes_left > 0 {
                self.changes.nonnegative()? - 1
            } else {
                -1
            };
        }
        self.index += 1;
        Some(Some(self.size))
    }
}

fn walk(bytes: &[u8], bounds: &[i32]) -> Option<Vec<i64>> {
    let (boxes, trailing) = bounds.as_chunks::<2>();
    if boxes.len() != 8 || !trailing.is_empty() {
        return None;
    }
    let mut readers = [const { None }; 8];
    for (slot, &[start, end]) in readers.iter_mut().zip(boxes) {
        if [start, end] != [-1, -1] {
            let range = usize::try_from(start).ok()?..usize::try_from(end).ok()?;
            *slot = Some(bytes.get(range)?);
        }
    }
    let reader = |index: usize| readers[index]?.get(12..).map(Reader);
    let has_fixed = readers[0].is_some();
    let (count, mut sizes) = sample_sizes(reader(usize::from(!has_fixed))?, !has_fixed)?;
    if count == 0 {
        return Some(vec![0, 0]);
    }
    if count > 1_000_000 {
        return None;
    }
    let longs = readers[2].is_none();
    let mut chunks = Chunks::new(reader(4)?, reader(if longs { 3 } else { 2 })?, longs)?;
    let mut stts = reader(5)?;
    let mut delta_changes = stts.nonnegative()? - 1;
    let mut delta_left = stts.nonnegative()?;
    let mut delta = stts.nonnegative()?;

    let mut ctts = if readers[7].is_some() {
        Some(reader(7)?)
    } else {
        None
    };
    let mut offset_changes = match &mut ctts {
        Some(reader) => reader.nonnegative()?,
        None => 0,
    };
    let mut offset_left = 0i32;
    let mut offset = 0;

    let mut stss = if readers[6].is_some() {
        Some(reader(6)?)
    } else {
        None
    };
    let mut sync_left = match &mut stss {
        Some(reader) => reader.nonnegative()?,
        None => 0,
    };
    let mut next_sync = -1;
    if sync_left == 0 {
        stss = None;
    } else {
        next_sync = stss.as_mut()?.nonnegative()? - 1;
    }

    let mut rows = Vec::with_capacity(2 + count as usize * 3);
    rows.extend([0, 1]);
    let mut time = 0i64;
    let mut chunk_left = 0;
    'samples: for index in 0..count {
        while chunk_left == 0 {
            let Some(size) = chunks.advance()? else {
                break 'samples;
            };
            chunk_left = size;
        }

        if let Some(reader) = &mut ctts {
            while offset_left == 0 && offset_changes > 0 {
                offset_left = reader.nonnegative()?;
                offset = reader.int()?;
                offset_changes -= 1;
            }
            offset_left -= 1;
        }

        let size = sizes.next_size()?;
        let keyframe = stss.is_none() || index == next_sync;
        if index == next_sync {
            sync_left -= 1;
            if sync_left > 0 {
                next_sync = stss.as_mut()?.nonnegative()? - 1;
            }
        }
        rows.extend([
            time.wrapping_add(i64::from(offset)),
            i64::from(size),
            i64::from(keyframe),
        ]);
        time = time.wrapping_add(i64::from(delta));
        delta_left -= 1;
        if delta_left == 0 && delta_changes > 0 {
            delta_left = stts.nonnegative()?;
            delta = stts.int()?;
            delta_changes -= 1;
        }
        chunk_left -= 1;
    }
    rows[0] = time.wrapping_add(i64::from(offset));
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

pub fn mp4_sample_walk_for_parity(hex: String, ranges: String) -> Result<Vec<i64>, String> {
    let bounds: Vec<i32> = ranges
        .split(',')
        .filter_map(|value| value.parse().ok())
        .collect();
    Ok(from_hex(&hex)
        .and_then(|bytes| walk(&bytes, &bounds))
        .unwrap_or_else(|| vec![i64::MIN]))
}

fn native<'local>(
    env: &JNIEnv<'local>,
    bytes: &JByteArray<'local>,
    bounds: &JIntArray<'local>,
) -> Option<JLongArray<'local>> {
    if env.get_array_length(bytes).ok()? > 16 * 1024 * 1024
        || env.get_array_length(bounds).ok()? != 16
    {
        return None;
    }
    let bytes = env.convert_byte_array(bytes).ok()?;
    let mut ranges = [0; 16];
    env.get_int_array_region(bounds, 0, &mut ranges).ok()?;
    let rows = walk(&bytes, &ranges)?;
    let out = env.new_long_array(i32::try_from(rows.len()).ok()?).ok()?;
    env.set_long_array_region(&out, 0, &rows).ok()?;
    Some(out)
}

// SAFETY: JNI resolves this export to DesktopMp4SampleWalk.walkNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopMp4SampleWalk_walkNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bytes: JByteArray<'local>,
    bounds: JIntArray<'local>,
) -> jlongArray {
    native(&env, &bytes, &bounds).map_or(std::ptr::null_mut(), JLongArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::walk;
    fn table(data: &[i32]) -> Vec<u8> {
        let mut box_bytes = vec![0; 12];
        for value in data {
            box_bytes.extend(value.to_be_bytes());
        }
        box_bytes
    }

    #[test]
    fn zero_declared_samples_need_no_other_tables() {
        let bytes = table(&[9, 0]);
        let mut bounds = [-1; 16];
        bounds[..2].copy_from_slice(&[0, bytes.len() as i32]);
        assert_eq!(walk(&bytes, &bounds), Some(vec![0, 0]));
    }

    #[test]
    fn preserves_a_complete_prefix_and_signed_offsets() {
        let boxes = [
            table(&[4, 3]),
            vec![],
            table(&[1, 0]),
            vec![],
            table(&[1, 1, 2, 1]),
            table(&[2, 1, 12, 4, -3]),
            table(&[1, 2]),
            table(&[1, 2, -5]),
        ];
        let mut bounds = [-1; 16];
        let mut bytes = Vec::new();
        for (index, leaf) in boxes
            .iter()
            .enumerate()
            .filter(|(_, leaf)| !leaf.is_empty())
        {
            bounds[index * 2] = bytes.len() as i32;
            bytes.extend(leaf);
            bounds[index * 2 + 1] = bytes.len() as i32;
        }
        assert_eq!(walk(&bytes, &bounds), Some(vec![4, 1, -5, 4, 0, 7, 4, 1]));
    }
}

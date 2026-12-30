use jni::{
    JNIEnv,
    objects::{JClass, JIntArray, JLongArray},
    sys::{jdouble, jlongArray},
};
use std::collections::{BTreeMap, HashSet};

const MIN_REFERENCE_GAP: i64 = 500;
const ENDPOINT_TOLERANCE: i64 = 200;
const CONTEXT_SHIFT_TOLERANCE: i64 = 500;
const MIN_DURATION: i64 = 800;

type Cue = [i64; 2];
type Retimed = [i64; 4];
type Group = [i64; 4];

#[derive(Clone, Copy)]
struct Alignment {
    scale: f64,
    intercept: f64,
}

impl Alignment {
    fn transform(self, input: i64) -> i64 {
        let value = input as f64 * self.scale + self.intercept;
        let floor = value.floor();
        ((floor + f64::from(value - floor >= 0.5)) as i64).max(0)
    }
}

fn valid(cue: Cue) -> bool {
    cue[0] >= 0 && cue[1] > cue[0]
}

struct Timing<'a> {
    reference: &'a [Cue],
    target: &'a [Cue],
    retimed: &'a [Retimed],
    groups: &'a [Group],
    estimated: HashSet<i64>,
    alignment: Alignment,
}

impl Timing<'_> {
    fn supported(&self, group: usize, direction: isize, shift: i64) -> bool {
        for distance in 1..=2 {
            let Some(neighbor) = group.checked_add_signed(direction * distance) else {
                break;
            };
            let Some(&[r, rc, t, tc]) = self.groups.get(neighbor) else {
                break;
            };
            if rc != 1 || tc != 1 {
                continue;
            }
            if let (Some(&reference), Some(&target)) =
                (self.reference.get(r as usize), self.target.get(t as usize))
                && valid(reference)
                && valid(target)
            {
                let neighbor_shift = reference[0].wrapping_sub(self.alignment.transform(target[0]));
                return neighbor_shift.wrapping_sub(shift).wrapping_abs()
                    <= CONTEXT_SHIFT_TOLERANCE;
            }
        }
        false
    }

    fn ambiguous(&self, index: usize, start: i64, end: i64) -> bool {
        let first = index.saturating_sub(2);
        let last = (index + 3).min(self.reference.len() - 1);
        (first..=last)
            .filter(|&other| other != index && other != index + 1)
            .any(|other| {
                let cue = self.reference[other];
                !valid(cue)
                    || (cue[0] < end && cue[1] > start)
                    || cue[0].wrapping_sub(end).wrapping_abs() <= ENDPOINT_TOLERANCE
            })
    }

    fn change(&self, group: usize, updates: &BTreeMap<usize, i64>) -> Option<(usize, i64)> {
        let [r, rc, t, tc] = self.groups[group];
        if rc != 2 || tc != 2 {
            return None;
        }
        let (r, t) = (usize::try_from(r).ok()?, usize::try_from(t).ok()?);
        let [a, b] = *self
            .reference
            .get(r..r.checked_add(2)?)?
            .first_chunk::<2>()?;
        let [c, d] = *self.target.get(t..t.checked_add(2)?)?.first_chunk::<2>()?;
        if ![a, b, c, d].into_iter().all(valid)
            || self.estimated.contains(&a[0])
            || self.estimated.contains(&b[0])
            || a[0] >= b[0]
            || b[0].wrapping_sub(a[1]) < MIN_REFERENCE_GAP
            || self.ambiguous(r, a[1], b[0])
            || c[0] >= d[0]
            || c[1] > d[0]
            || t.checked_sub(1)
                .is_some_and(|previous| self.target[previous][1] > c[0])
            || self.target.get(t + 2).is_some_and(|next| d[1] > next[0])
        {
            return None;
        }

        let start = |index| {
            updates
                .get(&index)
                .copied()
                .unwrap_or(self.retimed[index][2])
        };
        let [first_original_start, first_original_end, _, first_end] = self.retimed[t];
        let [second_original_start, second_original_end, _, second_end] = self.retimed[t + 1];
        let first_start = start(t);
        let second_start = start(t + 1);
        if !valid([first_start, first_end])
            || !valid([second_start, second_end])
            || [first_original_start, first_original_end] != c
            || [second_original_start, second_original_end] != d
            || first_end > second_start
            || first_start.wrapping_sub(a[0]).wrapping_abs() > ENDPOINT_TOLERANCE
            || second_end.wrapping_sub(b[1]).wrapping_abs() > ENDPOINT_TOLERANCE
        {
            return None;
        }

        let proposed = b[0];
        let adjustment = proposed.wrapping_sub(second_start);
        if !(250..=1250).contains(&adjustment) {
            return None;
        }
        let shift = a[0].wrapping_sub(self.alignment.transform(c[0]));
        if !self.supported(group, -1, shift)
            || !self.supported(group, 1, shift)
            || proposed < first_end
            || proposed >= second_end
            || (t + 2 < self.retimed.len() && proposed >= start(t + 2))
        {
            return None;
        }

        let duration = second_end.wrapping_sub(proposed);
        if duration < MIN_DURATION
            || duration.wrapping_mul(2) < second_end.wrapping_sub(second_start)
        {
            return None;
        }
        Some((t + 1, proposed))
    }

    fn refine(&self) -> Vec<i64> {
        if self.retimed.len() != self.target.len() {
            return Vec::new();
        }
        let mut updates = BTreeMap::new();
        for group in 0..self.groups.len() {
            if let Some((index, start)) = self.change(group, &updates) {
                updates.insert(index, start);
            }
        }
        updates
            .into_iter()
            .flat_map(|(index, start)| [index as i64, start])
            .collect()
    }
}

fn chunks<const N: usize>(data: &[i64]) -> Option<&[[i64; N]]> {
    let (chunks, trailing) = data.as_chunks::<N>();
    trailing.is_empty().then_some(chunks)
}

fn refine(packed: [&[i64]; 5], alignment: Alignment) -> Option<Vec<i64>> {
    if !alignment.scale.is_finite() || !alignment.intercept.is_finite() {
        return None;
    }
    let timing = Timing {
        reference: chunks(packed[0])?,
        target: chunks(packed[1])?,
        retimed: chunks(packed[2])?,
        groups: chunks(packed[3])?,
        estimated: packed[4].iter().copied().collect(),
        alignment,
    };
    if timing
        .groups
        .iter()
        .any(|group| group[0] < 0 || group[2] < 0)
    {
        return None;
    }
    Some(timing.refine())
}

pub fn grouped_reply_for_parity(raw: String, settings: String) -> Result<Vec<i64>, String> {
    let fields = |text: &str| {
        text.split(',')
            .filter_map(|field| field.parse::<i64>().ok())
            .collect::<Vec<_>>()
    };
    let tables: Vec<_> = raw.split(';').map(fields).collect();
    let values = fields(&settings);
    let (Ok(tables), &[scale, intercept]) = (<[_; 5]>::try_from(tables), values.as_slice()) else {
        return Ok(Vec::new());
    };
    let alignment = Alignment {
        scale: f64::from_bits(scale as u64),
        intercept: f64::from_bits(intercept as u64),
    };
    Ok(refine(tables.each_ref().map(Vec::as_slice), alignment).unwrap_or_default())
}

fn native<'local>(
    env: &JNIEnv<'local>,
    data: &JLongArray<'local>,
    sizes: &JIntArray<'local>,
    alignment: Alignment,
) -> Option<JLongArray<'local>> {
    let count = env.get_array_length(data).ok()?;
    if count > 280_000 || env.get_array_length(sizes).ok()? != 4 {
        return None;
    }
    let mut sizes_buffer = [0; 4];
    env.get_int_array_region(sizes, 0, &mut sizes_buffer).ok()?;
    let mut values = vec![0; count as usize];
    env.get_long_array_region(data, 0, &mut values).ok()?;
    let [a, b, c, d] = sizes_buffer.map(|value| value as usize);
    let (a, rest) = values.split_at_checked(a)?;
    let (b, rest) = rest.split_at_checked(b)?;
    let (c, rest) = rest.split_at_checked(c)?;
    let (d, e) = rest.split_at_checked(d)?;
    let changes = refine([a, b, c, d, e], alignment)?;
    let result = env
        .new_long_array(i32::try_from(changes.len()).ok()?)
        .ok()?;
    env.set_long_array_region(&result, 0, &changes).ok()?;
    Some(result)
}

// SAFETY: JNI resolves this export to DesktopGroupedReply.refineNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopGroupedReply_refineNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    data: JLongArray<'local>,
    sizes: JIntArray<'local>,
    scale: jdouble,
    intercept: jdouble,
) -> jlongArray {
    native(&env, &data, &sizes, Alignment { scale, intercept })
        .map_or(std::ptr::null_mut(), JLongArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::{Alignment, refine};

    const REFERENCE: &[i64] = &[0, 700, 1800, 3150, 4500, 6400, 8000, 9400];
    const TARGET: &[i64] = &[0, 700, 1800, 3000, 3500, 6400, 8000, 9400];
    const RETIMED: &[i64] = &[
        0, 700, 0, 700, 1800, 3000, 1800, 3150, 3500, 6400, 3800, 6400, 8000, 9400, 8000, 9400,
    ];
    const GROUPS: &[i64] = &[0, 1, 0, 1, 1, 2, 1, 2, 3, 1, 3, 1];
    const ALIGNMENT: Alignment = Alignment {
        scale: 1.0,
        intercept: 0.0,
    };

    #[test]
    fn delays_second_cue_when_independent_neighbors_support_it() {
        assert_eq!(
            refine([REFERENCE, TARGET, RETIMED, GROUPS, &[]], ALIGNMENT),
            Some(vec![2, 4500])
        );
    }

    #[test]
    fn does_not_use_estimated_reference_ends_or_lack_of_context() {
        assert_eq!(
            refine([REFERENCE, TARGET, RETIMED, GROUPS, &[1800]], ALIGNMENT),
            Some(vec![])
        );
        assert_eq!(
            refine([REFERENCE, TARGET, RETIMED, &GROUPS[..8], &[]], ALIGNMENT),
            Some(vec![])
        );
    }
}

#![deny(unsafe_code)]

use jni::{
    JNIEnv,
    objects::{JClass, JDoubleArray, JIntArray, JLongArray, JObject},
    sys::jlongArray,
};

const BAND: usize = 28;
const MAX_CUES: usize = 30_000;
const MAX_CELLS: usize = 1_800_000;
const SHAPES: [(usize, usize); 6] = [(1, 1), (1, 2), (2, 1), (1, 3), (3, 1), (2, 2)];
const SKIP_REFERENCE: u8 = 7;
const SKIP_TARGET: u8 = 8;
const START: u8 = 9;

struct Input {
    reference_starts: Vec<f64>,
    reference_ends: Vec<f64>,
    estimated: Vec<i32>,
    target_starts: Vec<f64>,
    target_ends: Vec<f64>,
    centers: Vec<usize>,
}

struct Row {
    offset: usize,
    start: usize,
    end: usize,
}

struct Grid {
    rows: Vec<Row>,
    costs: Vec<f64>,
    steps: Vec<u8>,
    group_costs: Vec<f64>,
}

impl Grid {
    fn new(input: &Input) -> Option<Self> {
        let reference = input.reference_starts.len();
        let target = input.target_starts.len();
        if reference > MAX_CUES
            || target > MAX_CUES
            || input.reference_ends.len() != reference
            || input.target_ends.len() != target
            || input.centers.len() != target + 1
            || input.estimated.len() != reference + 1
            || input.centers.iter().any(|&center| center > reference)
        {
            return None;
        }
        if [
            &input.reference_starts,
            &input.reference_ends,
            &input.target_starts,
            &input.target_ends,
        ]
        .into_iter()
        .flatten()
        .any(|value| !value.is_finite())
        {
            return None;
        }
        let mut size = 0;
        let rows = input
            .centers
            .iter()
            .enumerate()
            .map(|(t, &center)| {
                let start = if t == 0 {
                    0
                } else {
                    center.saturating_sub(BAND)
                };
                let end = reference.min(center + BAND);
                let row = Row {
                    offset: size,
                    start,
                    end,
                };
                size += end - start + 1;
                row
            })
            .collect();
        if size > MAX_CELLS {
            return None;
        }
        let mut grid = Self {
            rows,
            costs: vec![f64::INFINITY; size],
            steps: vec![0; size],
            group_costs: vec![0.0; size],
        };
        grid.costs[0] = 0.0;
        grid.steps[0] = START;
        Some(grid)
    }

    fn index(&self, t: usize, r: usize) -> Option<usize> {
        let row = self.rows.get(t)?;
        (row.start..=row.end)
            .contains(&r)
            .then(|| row.offset + r - row.start)
    }

    fn relax(&mut self, t: usize, r: usize, cost: f64, step: u8, group_cost: f64) {
        if let Some(index) = self.index(t, r)
            && (self.steps[index] == 0 || cost + 1e-9 < self.costs[index])
        {
            self.costs[index] = cost;
            self.steps[index] = step;
            self.group_costs[index] = group_cost;
        }
    }

    fn backtrack(&self, mut t: usize, mut r: usize) -> Option<Vec<PathStep>> {
        let mut path = Vec::new();
        while t != 0 || r != 0 {
            let index = self.index(t, r)?;
            let (code, r_count, t_count) = match self.steps[index] {
                step @ 1..=6 => {
                    let (r_count, t_count) = SHAPES[usize::from(step - 1)];
                    (1, r_count, t_count)
                }
                SKIP_REFERENCE => (2, 1, 0),
                SKIP_TARGET => (3, 0, 1),
                _ => return None,
            };
            r = r.checked_sub(r_count)?;
            t = t.checked_sub(t_count)?;
            path.push(PathStep {
                code,
                r,
                t,
                r_count,
                t_count,
                cost: self.group_costs[index],
            });
        }
        path.reverse();
        Some(path)
    }
}

struct PathStep {
    code: i64,
    r: usize,
    t: usize,
    r_count: usize,
    t_count: usize,
    cost: f64,
}

impl PathStep {
    fn wire(&self) -> [i64; 6] {
        [
            self.code,
            self.r as i64,
            self.t as i64,
            self.r_count as i64,
            self.t_count as i64,
            self.cost.to_bits() as i64,
        ]
    }
}

fn group_cost(input: &Input, r: usize, t: usize, r_count: usize, t_count: usize) -> f64 {
    let reference_start = input.reference_starts[r];
    let reference_end = input.reference_ends[r + r_count - 1];
    let target_start = input.target_starts[t];
    let target_end = input.target_ends[t + t_count - 1];
    let reference_duration = (reference_end - reference_start).max(1.0);
    let target_duration = (target_end - target_start).max(1.0);
    let reference_mid = (reference_start + reference_end) * 0.5;
    let target_mid = (target_start + target_end) * 0.5;
    let start = (reference_start - target_start).abs() / 1250.0;
    let end = (reference_end - target_end).abs() / 1250.0;
    let mid = (reference_mid - target_mid).abs() / 1500.0;
    let duration = (reference_duration - target_duration).abs() / 2000.0;
    if input.estimated[r + r_count] != input.estimated[r] {
        start * 0.58 + end * 0.16 + mid * 0.16 + duration * 0.10
    } else {
        start * 0.34 + end * 0.34 + mid * 0.18 + duration * 0.14
    }
}

enum Match {
    NoPath,
    Tied,
    Path(Vec<PathStep>),
}

fn match_cues(input: &Input, mut check_cancelled: impl FnMut() -> Option<()>) -> Option<Match> {
    let mut grid = Grid::new(input)?;
    let target = input.target_starts.len();
    let reference = input.reference_starts.len();
    for t in 0..=target {
        if t % 32 == 0 {
            check_cancelled()?;
        }
        for r in grid.rows[t].start..=grid.rows[t].end {
            let index = grid.rows[t].offset + r - grid.rows[t].start;
            if grid.steps[index] == 0 {
                continue;
            }
            let cost = grid.costs[index];
            if r < grid.rows[t].end {
                grid.relax(t, r + 1, cost + 1.35, SKIP_REFERENCE, 0.0);
            }
            if t < target {
                grid.relax(t + 1, r, cost + 1.85, SKIP_TARGET, 0.0);
            }
            for (shape, (r_count, t_count)) in SHAPES.into_iter().enumerate() {
                let next_r = r + r_count;
                let next_t = t + t_count;
                if next_r > reference || next_t > target {
                    continue;
                }
                let row = &grid.rows[next_t];
                if next_r < row.start || next_r > row.end {
                    continue;
                }
                let local = group_cost(input, r, t, r_count, t_count);
                if local.is_finite() && local <= 8.0 {
                    let result = cost + local + 0.10 * (r_count + t_count - 2) as f64;
                    grid.relax(next_t, next_r, result, (shape + 1) as u8, local);
                }
            }
        }
    }
    check_cancelled()?;

    let row = &grid.rows[target];
    let mut best = f64::INFINITY;
    let mut last = None;
    let mut tied = false;
    for r in row.start..=row.end {
        let index = row.offset + r - row.start;
        if grid.steps[index] == 0 {
            continue;
        }
        let cost = grid.costs[index];
        if cost < best || last.is_none() {
            best = cost;
            last = Some(r);
            tied = false;
        } else if cost == best {
            tied = true;
        }
    }
    match (last, tied) {
        (None, _) => Some(Match::NoPath),
        (_, true) => Some(Match::Tied),
        (Some(r), false) => Some(Match::Path(grid.backtrack(target, r)?)),
    }
}

fn fixture(reference: &str, target: &str, estimated: &str, band: &str) -> Option<Input> {
    fn timeline(text: &str) -> Option<(Vec<f64>, Vec<f64>)> {
        if !(1..=512).contains(&text.split(';').count()) {
            return None;
        }
        text.split(';')
            .map(|value| {
                let (start, end) = value.split_once(':')?;
                Some((
                    f64::from(start.parse::<i32>().ok()?),
                    f64::from(end.parse::<i32>().ok()?),
                ))
            })
            .collect()
    }
    let (reference_starts, reference_ends) = timeline(reference)?;
    let (target_starts, target_ends) = timeline(target)?;
    let mut prefix = vec![0];
    let units: Vec<u16> = estimated.encode_utf16().collect();
    for index in 0..reference_starts.len() {
        prefix.push(prefix[index] + i32::from(units.get(index) == Some(&u16::from(b'1'))));
    }
    let centers = if band.trim().is_empty() {
        target_starts
            .iter()
            .chain(target_ends.last())
            .map(|&time| {
                reference_starts
                    .iter()
                    .position(|&start| start >= time)
                    .unwrap_or(reference_starts.len())
            })
            .collect()
    } else {
        band.split(',')
            .map(|value| value.parse::<usize>().ok())
            .collect::<Option<Vec<_>>>()?
    };
    Some(Input {
        reference_starts,
        reference_ends,
        estimated: prefix,
        target_starts,
        target_ends,
        centers,
    })
}

pub fn cue_matches_for_parity(
    reference: String,
    target: String,
    estimated: String,
    band: String,
) -> Result<Vec<String>, String> {
    let result = fixture(&reference, &target, &estimated, &band)
        .and_then(|input| match_cues(&input, || Some(())));
    Ok(match result {
        Some(Match::Tied) => vec!["tie".to_string()],
        Some(Match::Path(path)) => path
            .iter()
            .map(|step| step.wire().map(|value| value.to_string()).join(","))
            .collect(),
        _ => Vec::new(),
    })
}

fn doubles(env: &JNIEnv, input: &JDoubleArray) -> Option<Vec<f64>> {
    let n = env.get_array_length(input).ok()? as usize;
    if n > MAX_CUES {
        return None;
    }
    let mut values = vec![0.0; n];
    env.get_double_array_region(input, 0, &mut values).ok()?;
    Some(values)
}

fn ints(env: &JNIEnv, input: &JIntArray) -> Option<Vec<i32>> {
    let n = env.get_array_length(input).ok()? as usize;
    if n > MAX_CUES + 1 {
        return None;
    }
    let mut values = vec![0; n];
    env.get_int_array_region(input, 0, &mut values).ok()?;
    Some(values)
}

#[expect(
    unsafe_code,
    reason = "The JVM resolves this exact native method symbol"
)]
// SAFETY: This is the unique JNI name and matches the JVM static native declaration.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopCueMatcher_matchNative<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    reference_starts: JDoubleArray<'local>,
    reference_ends: JDoubleArray<'local>,
    estimated: JIntArray<'local>,
    target_starts: JDoubleArray<'local>,
    target_ends: JDoubleArray<'local>,
    centers: JIntArray<'local>,
    cancellation: JObject<'local>,
) -> jlongArray {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let input = Input {
            reference_starts: doubles(&env, &reference_starts)?,
            reference_ends: doubles(&env, &reference_ends)?,
            estimated: ints(&env, &estimated)?,
            target_starts: doubles(&env, &target_starts)?,
            target_ends: doubles(&env, &target_ends)?,
            centers: ints(&env, &centers)?
                .into_iter()
                .map(|x| usize::try_from(x).ok())
                .collect::<Option<_>>()?,
        };
        let result = match_cues(&input, || {
            if !cancellation.is_null() {
                // If the caller throws, leave the JVM exception pending for Kotlin.
                let response = env
                    .call_method(&cancellation, "invoke", "()Ljava/lang/Object;", &[])
                    .ok()?
                    .l()
                    .ok()?;
                env.delete_local_ref(response).ok()?;
            }
            Some(())
        })?;
        let values: Vec<i64> = match result {
            Match::Tied => return None, // Kotlin applies the original JVM map tie order.
            Match::NoPath => Vec::new(),
            Match::Path(path) => path.iter().flat_map(PathStep::wire).collect(),
        };
        let output = env.new_long_array(i32::try_from(values.len()).ok()?).ok()?;
        env.set_long_array_region(&output, 0, &values).ok()?;
        Some(JLongArray::into_raw(output))
    }))
    .ok()
    .flatten()
    .unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_group_shape_and_local_cost() {
        let input = fixture("0:1000;1100:3000", "0:3000", "", "").unwrap();
        let Some(Match::Path(path)) = match_cues(&input, || Some(())) else {
            panic!("missing path")
        };
        assert_eq!(path.len(), 1);
        assert_eq!(path[0].wire(), [1, 0, 0, 2, 1, 0]);
    }

    #[test]
    fn cancels_and_rejects_out_of_bounds_centers() {
        let input = fixture("0:1000", "0:1000", "", "").unwrap();
        assert!(match_cues(&input, || None).is_none());
        let invalid = fixture("0:1000", "0:1000", "", "2,0").unwrap();
        assert!(match_cues(&invalid, || Some(())).is_none());
    }
}

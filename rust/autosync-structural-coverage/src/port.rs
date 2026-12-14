#[derive(Default)]
struct Segment {
    matched: usize,
    groups: usize,
    cost: f64,
}

pub struct StructuralCoverage {
    size: usize,
    bounds: [usize; 4],
    segments: [Segment; 3],
    previous_end: usize,
}

impl StructuralCoverage {
    pub fn new(size: usize) -> Option<Self> {
        if !(4..=i32::MAX as usize / 3).contains(&size) {
            return None;
        }
        Some(Self {
            size,
            bounds: [0, size / 3, size * 2 / 3, size],
            segments: Default::default(),
            previous_end: 0,
        })
    }

    pub fn add(&mut self, start: usize, count: usize, cost: f64) -> Option<()> {
        if !(1..=3).contains(&count) || start < self.previous_end || start > self.size - count {
            return None;
        }
        let end = start + count;
        self.previous_end = end;
        for (segment, stats) in self.segments.iter_mut().enumerate() {
            let first = start.max(self.bounds[segment]);
            let last = end.min(self.bounds[segment + 1]);
            stats.matched += last.saturating_sub(first);
        }
        // Assign a group's cost to its original midpoint bucket, even when
        // some of that group's cues fall on the other side of a boundary.
        let midpoint = start + (count - 1) / 2;
        let stats = &mut self.segments[midpoint * 3 / self.size];
        stats.cost += cost;
        stats.groups += 1;
        Some(())
    }

    pub fn passed(&self) -> i32 {
        self.segments
            .iter()
            .enumerate()
            .filter(|(segment, stats)| {
                let length = self.bounds[segment + 1] - self.bounds[*segment];
                stats.groups >= length.min(4)
                    && stats.matched as f64 / length as f64 >= 0.72
                    && stats.cost / stats.groups as f64 <= 1.35
            })
            .count() as i32
    }
}

pub fn structural_coverage_for_parity(target_size: i64, group_text: String) -> Result<i64, String> {
    if !(4..=40_000).contains(&target_size) {
        return Ok(0);
    }
    let Some(mut coverage) = StructuralCoverage::new(target_size as usize) else {
        return Ok(0);
    };
    for raw in group_text.split(';') {
        let fields: Vec<i32> = raw
            .split(',')
            .filter_map(|part| part.parse().ok())
            .collect();
        let [start, count, cost] = fields[..] else {
            return Ok(0);
        };
        if start < 0
            || count < 0
            || coverage
                .add(start as usize, count as usize, f64::from(cost) / 100.0)
                .is_none()
        {
            return Ok(0);
        }
    }
    Ok(i64::from(coverage.passed()))
}

#[cfg(test)]
mod tests {
    use super::structural_coverage_for_parity;

    #[test]
    fn minimum_groups_and_cost_cutoffs_apply_to_each_third() {
        let groups = (0..12)
            .map(|i| format!("{i},1,{}", if i < 4 { 136 } else { 135 }))
            .collect::<Vec<_>>()
            .join(";");
        assert_eq!(structural_coverage_for_parity(12, groups), Ok(2));
        assert_eq!(
            structural_coverage_for_parity(6, "0,1,0;1,1,0;2,2,0;4,1,0;5,1,0".to_owned()),
            Ok(2)
        );
    }

    #[test]
    fn overlapping_input_is_not_accepted_by_the_accumulator() {
        assert_eq!(
            structural_coverage_for_parity(8, "0,3,20;1,2,20".to_owned()),
            Ok(0)
        );
    }
}

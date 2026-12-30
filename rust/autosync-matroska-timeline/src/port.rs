use jni::{
    JNIEnv,
    objects::{JClass, JIntArray, JLongArray},
    sys::{jlong, jlongArray},
};
use std::collections::HashMap;
use std::collections::hash_map::Entry;

const MIN_INDEXED_CUES: usize = 8;
const MAX_GAP_MS: i64 = 4_000;
const LAST_CUE_MS: i64 = 2_000;

#[derive(Clone, Copy)]
struct Cue {
    start: i64,
    duration: Option<i64>,
}

#[derive(Default)]
struct Track {
    pgs: bool,
    pending: Vec<Cue>,
}

fn ticks_to_ms(ticks: i64, scale: i64) -> Option<i64> {
    if ticks < 0 || scale <= 0 {
        return None;
    }
    if let Some(ns) = ticks.checked_mul(scale) {
        return Some(ns / 1_000_000);
    }
    let ms = ticks as f64 * scale as f64 / 1_000_000.0;
    (0.0..=i64::MAX as f64).contains(&ms).then_some(ms as i64)
}

fn should_pair(cues: &[Cue], peer: Option<usize>) -> bool {
    if let Some(count) = peer {
        let ordinary = cues.len().abs_diff(count);
        let paired = (cues.len() / 2).abs_diff(count);
        paired * 3 <= ordinary * 2
    } else {
        let explicit = cues.iter().filter(|cue| cue.duration.is_some()).count();
        explicit * 4 < cues.len() * 3
    }
}

fn append_timeline(output: &mut Vec<i64>, id: i32, track: &mut Track, peer: Option<usize>) {
    let cues = &mut track.pending;
    cues.sort_by_key(|cue| cue.start);
    cues.dedup_by_key(|cue| cue.start);
    let header = output.len();
    output.extend([i64::from(id), 0]);
    if track.pgs && cues.len() < 2 {
        return;
    }
    if track.pgs && should_pair(cues, peer) {
        for &[display, clear] in cues.as_slice().as_chunks::<2>().0 {
            let end = display
                .duration
                .and_then(|duration| display.start.checked_add(duration))
                .map_or(clear.start, |end| end.min(clear.start));
            if end > display.start {
                output.extend([display.start, end, 0]);
            }
        }
    } else {
        for (index, cue) in cues.iter().enumerate() {
            let duration = cue.duration.unwrap_or_else(|| {
                cues.get(index + 1).map_or(LAST_CUE_MS, |next| {
                    (next.start - cue.start).clamp(1, MAX_GAP_MS)
                })
            });
            output.extend([
                cue.start,
                cue.start.wrapping_add(duration),
                i64::from(cue.duration.is_none()),
            ]);
        }
    }
    output[header + 1] = ((output.len() - header - 2) / 3) as i64;
}

fn assemble(rows: &[i64], tracks: &[i32], scale: i64) -> Option<Vec<i64>> {
    let (rows, trailing_rows) = rows.as_chunks::<3>();
    let (tracks, trailing_tracks) = tracks.as_chunks::<2>();
    if !trailing_rows.is_empty() || !trailing_tracks.is_empty() {
        return None;
    }
    let mut order = Vec::new();
    let mut by_id = HashMap::<i32, Track>::new();
    for &[id, flags] in tracks {
        match by_id.entry(id) {
            Entry::Occupied(mut entry) => entry.get_mut().pgs = flags & 1 != 0,
            Entry::Vacant(entry) => {
                order.push(id);
                entry.insert(Track {
                    pgs: flags & 1 != 0,
                    ..Track::default()
                });
            }
        }
    }
    for &[id, start, duration] in rows {
        if let (Some(track), Some(start)) = (by_id.get_mut(&(id as i32)), ticks_to_ms(start, scale))
        {
            let duration = ticks_to_ms(duration, scale).filter(|&value| value > 0);
            track.pending.push(Cue { start, duration });
        }
    }
    let mut peers: Vec<usize> = tracks
        .iter()
        .filter(|track| track[1] & 7 == 0)
        .filter_map(|track| by_id.get(&track[0]))
        .map(|track| track.pending.len())
        .filter(|&count| count >= MIN_INDEXED_CUES)
        .collect();
    peers.sort_unstable();
    let peer = peers.get(peers.len() / 2).copied();
    let mut output = Vec::with_capacity(rows.len() * 3 + order.len() * 2);
    for id in order {
        append_timeline(&mut output, id, by_id.get_mut(&id)?, peer);
    }
    Some(output)
}

pub fn matroska_timeline_for_parity(rows: String, config: String) -> Result<Vec<i64>, String> {
    fn read_longs(text: &str) -> impl Iterator<Item = i64> {
        text.split(',').filter_map(|field| field.parse().ok())
    }
    let rows: Vec<_> = read_longs(&rows).collect();
    let mut settings = read_longs(&config);
    let Some(scale) = settings.next() else {
        return Ok(Vec::new());
    };
    let tracks: Vec<_> = settings.map(|value| value as i32).collect();
    Ok(assemble(&rows, &tracks, scale).unwrap_or_default())
}

fn native<'local>(
    env: &JNIEnv<'local>,
    rows: &JLongArray<'local>,
    tracks: &JIntArray<'local>,
    scale: i64,
) -> Option<JLongArray<'local>> {
    let row_count = env.get_array_length(rows).ok()?;
    let track_count = env.get_array_length(tracks).ok()?;
    if row_count > 3_000_000 || track_count > 2048 {
        return None;
    }
    let mut row_values = vec![0; row_count as usize];
    let mut track_values = vec![0; track_count as usize];
    env.get_long_array_region(rows, 0, &mut row_values).ok()?;
    env.get_int_array_region(tracks, 0, &mut track_values)
        .ok()?;
    let timeline = assemble(&row_values, &track_values, scale)?;
    let output = env
        .new_long_array(i32::try_from(timeline.len()).ok()?)
        .ok()?;
    env.set_long_array_region(&output, 0, &timeline).ok()?;
    Some(output)
}

// SAFETY: JNI resolves this export to DesktopMatroskaTimeline.assembleNative.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nuvio_app_features_autosync_DesktopMatroskaTimeline_assembleNative<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    rows: JLongArray<'local>,
    tracks: JIntArray<'local>,
    scale: jlong,
) -> jlongArray {
    native(&env, &rows, &tracks, scale).map_or(std::ptr::null_mut(), JLongArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::assemble;

    #[test]
    fn preserves_duration_at_first_occurrence_and_estimates_the_final_end() {
        let input = [2, 80, -1, 2, 0, 20, 2, 0, 50];
        assert_eq!(
            assemble(&input, &[2, 0], 1_000_000),
            Some(vec![2, 2, 0, 20, 0, 80, 2080, 1])
        );
    }

    #[test]
    fn pairs_pgs_display_and_clear_ticks_when_no_durations_are_present() {
        let input = [2, 80, -1, 2, 0, -1, 2, 100, -1, 2, 130, -1, 2, 150, -1];
        assert_eq!(
            assemble(&input, &[2, 1], 1_000_000),
            Some(vec![2, 2, 0, 80, 0, 100, 130, 0])
        );
        assert_eq!(assemble(&input[..3], &[2, 1], 1_000_000), Some(vec![2, 0]));
    }
}

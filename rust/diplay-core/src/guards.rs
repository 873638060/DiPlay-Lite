//! R2 liveness decisions. Each call consumes the state before one UI event.
//! Only the caller mutates state or sends probes. Times are monotonic milliseconds.

const SILENCE_CHECK: i32 = 10;
const VIDEO_DEMAND: i32 = 20;
const VIDEO_CHECK: i32 = 21;

const WAIT: i64 = 0;
const PROBE: i64 = 1;
const RESTART: i64 = 2;
const ARM: i64 = 3;
const REPORT: i64 = 4;
const CANCEL: i64 = 5;

const COOLDOWN_MS: i64 = 90_000;

// Low three bits are the action. The upper bits are the newly scheduled
// interval, or the cooldown duration for a terminal action.
const fn scheduled(action: i64, delay_ms: i64) -> i64 {
    (delay_ms << 3) | action
}

/// Bit 0 of flags is session identity equality. Bits 1–2 hold attempts/stage.
/// The caller never passes an object address or a session identifier.
pub fn decide(kind: i32, flags: i32, now: i64, a: i64, b: i64, c: i64, d: i64) -> i64 {
    if now < 0 || !(0..=7).contains(&flags) {
        return -1;
    }
    let same_owner = flags & 1 != 0;
    let stage = flags >> 1;
    match kind {
        SILENCE_CHECK => {
            let (activity, previous_activity, deadline, last_restart) = (a, b, c, d);
            if activity < 0 || previous_activity < -1 || deadline < 0 || last_restart < -1 {
                return -1;
            }
            if !same_owner || activity != previous_activity {
                scheduled(ARM, 6_000)
            } else if now < deadline || stage == 3 {
                WAIT
            } else if stage < 2 {
                scheduled(PROBE, 2_500)
            } else if last_restart >= 0 && now - last_restart < COOLDOWN_MS {
                WAIT
            } else {
                scheduled(RESTART, COOLDOWN_MS)
            }
        }
        VIDEO_DEMAND => {
            let (demanded_at, cooldown_until) = (a, b);
            if stage != 0 || demanded_at < -1 || cooldown_until < 0 || c != 0 || d != 0 {
                return -1;
            }
            if same_owner && (demanded_at >= 0 || now < cooldown_until) {
                WAIT
            } else {
                scheduled(ARM, 4_000)
            }
        }
        VIDEO_CHECK => {
            let (video_rx, baseline_rx, deadline, demanded_at) = (a, b, c, d);
            if video_rx < -1 || baseline_rx < -1 || deadline < 0 || demanded_at < -1 {
                return -1;
            }
            if demanded_at < 0 {
                WAIT
            } else if !same_owner || video_rx > baseline_rx {
                CANCEL
            } else if now < deadline {
                WAIT
            } else if stage < 2 {
                scheduled(PROBE, 4_000)
            } else {
                // A missing picture alone must not interrupt music.
                scheduled(REPORT, COOLDOWN_MS)
            }
        }
        _ => -1,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn silence_uses_observation_time_and_preserves_restart_cooldown() {
        let check = |flags, now, activity| decide(SILENCE_CHECK, flags, now, activity, 1, 6000, 0);
        assert_eq!(check(0, 6000, 1), scheduled(ARM, 6000));
        assert_eq!(check(5, 6000, 2), scheduled(ARM, 6000));
        assert_eq!(check(1, 5999, 1), WAIT);
        assert_eq!(check(1, 6000, 1), scheduled(PROBE, 2500));
        assert_eq!(check(3, 6000, 1), scheduled(PROBE, 2500));
        assert_eq!(check(5, 89_999, 1), WAIT);
        assert_eq!(check(5, 90_000, 1), scheduled(RESTART, 90_000));
        assert_eq!(check(7, 180_000, 1), WAIT);
        assert_eq!(
            decide(SILENCE_CHECK, 5, 11_000, 0, 0, 11_000, -1),
            scheduled(RESTART, 90_000)
        );
    }

    #[test]
    fn picture_demand_never_defers_a_pending_deadline_or_restarts_music() {
        let touch = |flags, now, demand| decide(VIDEO_DEMAND, flags, now, demand, 90_000, 0, 0);
        assert_eq!(touch(0, 0, 0), scheduled(ARM, 4000));
        assert_eq!(touch(1, 89_999, -1), WAIT);
        assert_eq!(touch(1, 90_000, -1), scheduled(ARM, 4000));
        assert_eq!(touch(1, 90_000, 0), WAIT);
        let check = |flags, now, rx| decide(VIDEO_CHECK, flags, now, rx, 0, 4000, 0);
        assert_eq!(check(1, 3999, 0), WAIT);
        assert_eq!(check(1, 4000, 0), scheduled(PROBE, 4000));
        assert_eq!(check(3, 4000, 0), scheduled(PROBE, 4000));
        assert_eq!(check(5, 4000, 0), scheduled(REPORT, 90_000));
        assert_eq!(check(5, 4000, 1), CANCEL);
        assert_eq!(check(4, 4000, 0), CANCEL);
        assert_eq!(decide(VIDEO_CHECK, 7, 4000, 1, 0, 4000, -1), WAIT);
    }

    #[test]
    fn invalid_snapshots_do_not_become_actions() {
        assert_eq!(decide(19, 1, 0, 0, 0, 0, 0), -1);
        assert_eq!(decide(SILENCE_CHECK, 8, 0, 0, 0, 0, 0), -1);
        assert_eq!(decide(SILENCE_CHECK, 1, 0, 0, 0, -1, 0), -1);
        assert_eq!(decide(VIDEO_CHECK, 1, 0, 0, -2, 0, 0), -1);
        assert_eq!(decide(VIDEO_DEMAND, 1, 0, -1, 0, 1, 0), -1);
        assert_eq!(decide(VIDEO_DEMAND, 2, 0, -1, 0, 0, 0), -1);
    }
}

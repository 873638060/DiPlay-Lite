//! Wireless startup policy. All times are elapsed milliseconds from the same clock.
//! The caller resolves object identity locally. No session handles enter the core.

const FAILURE: i32 = 1;
const FIRST_FRAME: i32 = 2;
const STABLE: i32 = 3;
const DISCONNECTED: i32 = 4;
const MANUAL_RETRY: i32 = 5;
const BACKOFF_MS: [i64; 5] = [2_000, 4_000, 8_000, 16_000, 30_000];
const STABLE_MS: i64 = 60_000;

// Low three bits carry the post-event retry count. Higher bits carry a delay
// (0 = stop), an accepted/reset boolean, or the retained session flag on clear.
fn outcome(value: i64, retries: i64) -> i64 {
    (value << 3) | retries
}

/// a = prior retries. For FAILURE flag 1 identifies a configuration failure.
/// For FIRST_FRAME and STABLE flag 1 means the frame owner matches this session.
/// STABLE also supplies b = first frame time. c and d are reserved.
pub fn decide(kind: i32, flags: i32, now: i64, a: i64, b: i64, c: i64, d: i64) -> i64 {
    let retries = a;
    if !(0..=BACKOFF_MS.len() as i64).contains(&retries)
        || now < 0
        || b < 0
        || c != 0
        || d != 0
        || !(0..=1).contains(&flags)
    {
        return -1;
    }
    match kind {
        FAILURE => match BACKOFF_MS.get(retries as usize) {
            Some(&delay) if flags == 0 => outcome(delay, retries + 1),
            _ => outcome(0, retries),
        },
        FIRST_FRAME => outcome(i64::from(flags == 0), retries),
        STABLE if flags == 1 && now - b >= STABLE_MS => outcome(1, 0),
        STABLE => outcome(0, retries),
        DISCONNECTED if flags == 0 => outcome(0, retries),
        MANUAL_RETRY if flags == 0 => outcome(0, 0),
        _ => -1,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn retry_budget_caps_without_consuming_configuration_failures() {
        for (prior, delay) in [2_000, 4_000, 8_000, 16_000, 30_000, 0]
            .into_iter()
            .enumerate()
        {
            let prior = prior as i64;
            let next = decide(FAILURE, 0, 0, prior, 0, 0, 0);
            assert_eq!(next >> 3, delay);
            assert_eq!(next & 7, (prior + 1).min(5));
            assert_eq!(decide(FAILURE, 1, 0, prior, 0, 0, 0), prior);
            assert_eq!(decide(DISCONNECTED, 0, 0, prior, 0, 0, 0), prior);
            assert_eq!(decide(MANUAL_RETRY, 0, 0, prior, 0, 0, 0), 0);
        }
    }

    #[test]
    fn only_the_current_session_resets_after_a_full_minute() {
        assert_eq!(decide(FIRST_FRAME, 0, 100, 4, 0, 0, 0), 8 + 4);
        assert_eq!(decide(FIRST_FRAME, 1, 150, 4, 0, 0, 0), 4);
        assert_eq!(decide(STABLE, 1, 60_099, 4, 100, 0, 0), 4);
        assert_eq!(decide(STABLE, 1, 60_100, 4, 100, 0, 0), 8);
        assert_eq!(decide(STABLE, 0, i64::MAX, 4, 100, 0, 0), 4);
        assert_eq!(decide(STABLE, 1, 0, 4, i64::MAX, 0, 0), 4);
    }

    #[test]
    fn malformed_events_are_rejected_without_arithmetic_overflow() {
        assert_eq!(decide(6, 0, 0, 0, 0, 0, 0), -1);
        assert_eq!(decide(FAILURE, 0, 0, -1, 0, 0, 0), -1);
        assert_eq!(decide(FAILURE, 0, 0, 6, 0, 0, 0), -1);
        assert_eq!(decide(FAILURE, 2, 0, 0, 0, 0, 0), -1);
        assert_eq!(decide(STABLE, 1, i64::MAX, 0, i64::MIN, 0, 0), -1);
    }
}

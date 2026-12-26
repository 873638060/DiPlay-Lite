//! First TCP watchdog decisions for one event and its pre-event facts.
//! The Android scheduler owns the timers. No network IO or clock is read here.

const ARM_FULL: i32 = 30;
const ARM_EARLY: i32 = 31;
const ACCEPT: i32 = 32;
const ESTABLISH: i32 = 33;
const TERMINATE: i32 = 34;
const ARM_GRACE: i32 = 35;
const EXPIRE_FULL: i32 = 36;
const EXPIRE_EARLY: i32 = 37;

const STOPPED: i32 = 1;
const STARTED: i32 = 2;
const ACCEPTED: i32 = 4;
const ESTABLISHED: i32 = 8;
const STATE: i32 = STOPPED | STARTED | ACCEPTED | ESTABLISHED;
const SAME_LISTENER: i32 = 16;
const INTERNAL: i32 = 32;
const PEER_ACTIVITY: i32 = 64;

/// A timer returns delay_ms + 1 (immediate = 1), otherwise take = 1. Ignore = 0.
/// Invalid event, flags or parameters = -1. Unused fields must be zero.
pub fn decide(kind: i32, flags: i32, now: i64, a: i64, b: i64, c: i64, d: i64) -> i64 {
    let extra = match kind {
        ACCEPT => SAME_LISTENER | INTERNAL,
        EXPIRE_EARLY => PEER_ACTIVITY,
        _ => 0,
    };
    if flags & !(STATE | extra) != 0 || d != 0 {
        return -1;
    }
    let stopped = flags & STOPPED != 0;
    match kind {
        // now and a are nanoTime readings (current, StartSession sent).
        // b is the full deadline in ms, c the optional earlier check (0 = off).
        ARM_FULL | ARM_EARLY => {
            if b < 0 || c < 0 || (kind == ARM_FULL && c != 0) {
                return -1;
            }
            if flags & STATE != 0 || (kind == ARM_EARLY && !(1..b).contains(&c)) {
                return 0;
            }
            let deadline = if kind == ARM_FULL { b } else { c };
            let elapsed = now.wrapping_sub(a) / 1_000_000;
            deadline
                .checked_sub(elapsed)
                .and_then(|ms| ms.max(0).checked_add(1))
                .unwrap_or(-1)
        }
        _ if now != 0 || c != 0 => -1,
        // a is the grace duration in ms. A prior TCP accept does not block rearming.
        ARM_GRACE if a >= 0 && b == 0 => {
            if flags & (STOPPED | ESTABLISHED) != 0 {
                return 0;
            }
            a.checked_add(1).unwrap_or(-1)
        }
        // a and b are the scheduled and current timer generations, respectively.
        EXPIRE_FULL | EXPIRE_EARLY if a >= 0 && b >= 0 => {
            i64::from(a == b && flags & STATE == STARTED && flags & PEER_ACTIVITY == 0)
        }
        _ if a != 0 || b != 0 => -1,
        ACCEPT => i64::from(!stopped && flags & (SAME_LISTENER | INTERNAL) == SAME_LISTENER),
        ESTABLISH | TERMINATE => i64::from(!stopped),
        _ => -1,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn timer_delay_is_relative_to_first_start_and_clamped_when_overdue() {
        let full = |now| decide(ARM_FULL, 0, now, 0, 30_000, 0, 0);
        let early = |ms| decide(ARM_EARLY, 0, 11_999_999_999, 0, 30_000, ms, 0);
        assert_eq!(full(0), 30_001);
        assert_eq!(full(29_999_999_999), 2);
        assert_eq!(full(30_000_000_000), 1);
        assert_eq!(full(31_000_000_000), 1);
        assert_eq!(early(12_000), 2);
        assert_eq!(early(0), 0);
        assert_eq!(early(30_000), 0);
        for state in [STOPPED, STARTED, ACCEPTED, ESTABLISHED] {
            assert_eq!(decide(ARM_FULL, state, 0, 0, 30_000, 0, 0), 0);
            assert_eq!(decide(ARM_EARLY, state, 0, 0, 30_000, 12_000, 0), 0);
        }
    }

    #[test]
    fn callbacks_cannot_reactivate_cancelled_timers() {
        let expire = |kind, flags, generation| decide(kind, flags, 0, generation, 3, 0, 0);
        for kind in [EXPIRE_FULL, EXPIRE_EARLY] {
            assert_eq!(expire(kind, STARTED, 3), 1);
            assert_eq!(expire(kind, STARTED, 2), 0);
            for flags in [
                0,
                STARTED | ACCEPTED,
                STARTED | ESTABLISHED,
                STARTED | STOPPED,
            ] {
                assert_eq!(expire(kind, flags, 3), 0);
            }
        }
        assert_eq!(expire(EXPIRE_EARLY, STARTED | PEER_ACTIVITY, 3), 0);
        assert_eq!(decide(ARM_GRACE, ACCEPTED, 0, 5000, 0, 0, 0), 5001);
        assert_eq!(decide(ARM_GRACE, ESTABLISHED, 0, 5000, 0, 0, 0), 0);
    }

    #[test]
    fn listener_identity_stop_and_invalid_events() {
        let event = |kind, flags| decide(kind, flags, 0, 0, 0, 0, 0);
        assert_eq!(event(ACCEPT, SAME_LISTENER), 1);
        assert_eq!(event(ACCEPT, SAME_LISTENER | INTERNAL), 0);
        assert_eq!(event(ACCEPT, STOPPED | SAME_LISTENER), 0);
        assert_eq!(event(ACCEPT, 0), 0);
        for kind in [ESTABLISH, TERMINATE] {
            assert_eq!(event(kind, STARTED | ACCEPTED), 1);
            assert_eq!(event(kind, STOPPED), 0);
        }
        assert_eq!(event(ACCEPT, i32::MAX), -1);
        assert_eq!(event(38, 0), -1);
        assert_eq!(decide(ARM_GRACE, 0, 0, i64::MAX, 0, 0, 0), -1);
        assert_eq!(decide(ARM_FULL, 0, -1_000_000, 0, i64::MAX, 0, 0), -1);
        assert_eq!(decide(EXPIRE_FULL, STARTED, 0, -1, 0, 0, 0), -1);
    }
}

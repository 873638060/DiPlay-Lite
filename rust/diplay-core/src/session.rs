//! One host owns a state word. Rust advances it without retaining native handles.

const READY: i64 = 0;
const BOUND: i64 = 1;
const ACTIVE: i64 = 2;
const CLOSING: i64 = 3;
const STOPPED: i64 = 4;
const PHASE: i64 = 7;
const WAITING: i64 = 8;
const MAX_TOKEN: i32 = 0xff_ffff;
const RETRY: i64 = (MAX_TOKEN as i64) << 4;
const GENERATION_SHIFT: u32 = 28;

const BIND: i32 = 1;
const ACTIVATE: i32 = 2;
const ENDED: i32 = 3;
const WAIT_WIFI: i32 = 4;
const WIFI_ON: i32 = 5;
const ARM_RETRY: i32 = 6;
const FIRE_RETRY: i32 = 7;
const RESTART: i32 = 8;
const CLOSED: i32 = 9;
const STOP: i32 = 10;
const CANCEL_RETRY: i32 = 11;

/// Session ABI 1. Start at zero, then feed back the previous result shifted right by four.
/// Bits 0..2 are the phase, bit 3 the Wi-Fi wait, bits 4..27 the pending retry token
/// and bits 28..58 the generation. A successful transition echoes the event in the
/// low four result bits. An ignored event returns the same state with action zero.
/// Invalid input returns -1. The all-zero call probes the ABI without advancing it.
pub fn session_step(state: i64, event: i32, generation: i32, token: i32, flags: i32) -> i64 {
    if (state, event, generation, token, flags) == (0, 0, 0, 0, 0) {
        return 1;
    }
    let phase = state & PHASE;
    let waiting = state & WAITING != 0;
    let pending = state & RETRY;
    let current = state >> GENERATION_SHIFT;
    let token_event = matches!(event, ARM_RETRY | FIRE_RETRY | CANCEL_RETRY);
    if !(0..=i64::from(i32::MAX)).contains(&current)
        || generation < 0
        || phase > STOPPED
        || (phase == READY && pending != 0)
        || (phase >= CLOSING && (waiting || pending != 0))
        || !(BIND..=CANCEL_RETRY).contains(&event)
        || !(0..=MAX_TOKEN).contains(&token)
        || token_event != (token != 0)
        || !(0..=3).contains(&flags)
    {
        return -1;
    }

    // Bit 0 marks another owner or session. Bit 1 marks a platform veto.
    let ignored = state << 4;
    if flags != 0 || current != i64::from(generation) || phase == STOPPED {
        return ignored;
    }

    let base = current << GENERATION_SHIFT;
    let retry = i64::from(token) << 4;
    let next = match (phase, event) {
        (READY, BIND) => base | BOUND,
        (BOUND | ACTIVE, ACTIVATE) => base | ACTIVE,
        (BOUND | ACTIVE, ENDED) => (state & !PHASE) | BOUND,
        (READY | BOUND | ACTIVE, WAIT_WIFI) if !waiting => state | WAITING,
        (_, WIFI_ON) if waiting => state & !WAITING,
        (BOUND | ACTIVE, ARM_RETRY) if pending == 0 => state | retry,
        (_, FIRE_RETRY | CANCEL_RETRY) if pending == retry => state & !RETRY,
        (CLOSING, CLOSED) => base | READY,
        (CLOSING, RESTART) => return ignored,
        (_, RESTART | STOP) => {
            if generation == i32::MAX {
                return -1;
            }
            let phase = if event == STOP { STOPPED } else { CLOSING };
            ((current + 1) << GENERATION_SHIFT) | phase
        }
        _ => return ignored,
    };
    (next << 4) | i64::from(event)
}

#[cfg(test)]
mod tests {
    use super::*;

    // Feed the actual next state forward. The expected state is assertion-only.
    fn stream(steps: &[(i32, i32, i32, i32, bool, i64)]) {
        let mut state = 0;
        for &(event, generation, token, flags, accepted, expected) in steps {
            let result = session_step(state, event, generation, token, flags);
            let action = if accepted { event } else { 0 };
            assert_eq!(
                result,
                (expected << 4) | i64::from(action),
                "state={state} event={event} generation={generation} token={token} flags={flags}"
            );
            state = result >> 4;
        }
    }

    #[test]
    fn overlapping_sessions_and_retries_cannot_consume_a_new_owners_work() {
        let first = 13 << 4;
        let second = 14 << 4;
        stream(&[
            (BIND, 0, 0, 0, true, BOUND),
            (BIND, 0, 0, 0, false, BOUND),
            (ACTIVATE, 0, 0, 0, true, ACTIVE),
            (ARM_RETRY, 0, 13, 0, true, ACTIVE | first),
            (ARM_RETRY, 0, 14, 0, false, ACTIVE | first),
            (WAIT_WIFI, 0, 0, 0, true, ACTIVE | first | WAITING),
            (ACTIVATE, 0, 0, 0, true, ACTIVE),
            (ENDED, 0, 0, 1, false, ACTIVE),
            (ARM_RETRY, 0, 14, 0, true, ACTIVE | second),
            (FIRE_RETRY, 0, 13, 0, false, ACTIVE | second),
            (CANCEL_RETRY, 0, 13, 0, false, ACTIVE | second),
            (FIRE_RETRY, 0, 14, 1, false, ACTIVE | second),
            (ENDED, 0, 0, 0, true, BOUND | second),
            (CANCEL_RETRY, 0, 14, 0, true, BOUND),
            (FIRE_RETRY, 0, 14, 0, false, BOUND),
        ]);
    }

    #[test]
    fn restart_requires_current_teardown_and_wait_is_consumed_once() {
        let gen1 = 1 << GENERATION_SHIFT;
        stream(&[
            (WAIT_WIFI, 0, 0, 0, true, WAITING),
            (WAIT_WIFI, 0, 0, 0, false, WAITING),
            (WIFI_ON, 0, 0, 2, false, WAITING),
            (WIFI_ON, 0, 0, 0, true, READY),
            (WIFI_ON, 0, 0, 0, false, READY),
            (BIND, 0, 0, 0, true, BOUND),
            (ARM_RETRY, 0, 1, 0, true, BOUND | 16),
            (RESTART, 0, 0, 0, true, gen1 | CLOSING),
            (RESTART, 1, 0, 0, false, gen1 | CLOSING),
            (CLOSED, 0, 0, 0, false, gen1 | CLOSING),
            (BIND, 1, 0, 0, false, gen1 | CLOSING),
            (CLOSED, 1, 0, 0, true, gen1),
            (WAIT_WIFI, 1, 0, 0, true, gen1 | WAITING),
            (WIFI_ON, 0, 0, 0, false, gen1 | WAITING),
            (BIND, 1, 0, 0, true, gen1 | BOUND),
            (ARM_RETRY, 1, 1, 0, true, gen1 | BOUND | 16),
            (FIRE_RETRY, 0, 1, 0, false, gen1 | BOUND | 16),
            (FIRE_RETRY, 1, 1, 0, true, gen1 | BOUND),
        ]);
    }

    #[test]
    fn handoff_and_stop_block_all_late_events_including_teardown() {
        let closing = (1 << GENERATION_SHIFT) | CLOSING;
        let stopped = (2 << GENERATION_SHIFT) | STOPPED;
        stream(&[
            (BIND, 0, 0, 0, true, BOUND),
            (STOP, 0, 0, 1, false, BOUND),
            (RESTART, 0, 0, 0, true, closing),
            (STOP, 1, 0, 0, true, stopped),
            (CLOSED, 1, 0, 0, false, stopped),
        ]);
        for event in BIND..=CANCEL_RETRY {
            let token = i32::from(matches!(event, ARM_RETRY | FIRE_RETRY | CANCEL_RETRY));
            assert_eq!(session_step(stopped, event, 2, token, 0), stopped << 4);
            for flags in 1..=3 {
                assert_eq!(session_step(ACTIVE, event, 0, token, flags), ACTIVE << 4);
            }
        }
    }

    #[test]
    fn rejects_invalid_words_and_preserves_signed_abi_boundaries() {
        assert_eq!(session_step(0, 0, 0, 0, 0), 1);
        for state in [-1, 5, 6, 7, 11, 12, 16, 19, 20, 1 << 59, i64::MAX] {
            assert_eq!(session_step(state, STOP, 0, 0, 0), -1);
        }
        for (event, generation, token, flags) in [
            (0, 0, 0, 0),
            (12, 0, 0, 0),
            (STOP, -1, 0, 0),
            (STOP, 0, 1, 0),
            (ACTIVATE, 0, 0, -1),
            (ACTIVATE, 0, 0, 4),
            (ARM_RETRY, 0, -1, 0),
            (ARM_RETRY, 0, MAX_TOKEN + 1, 0),
            (ARM_RETRY, 0, 0, 0),
            (FIRE_RETRY, 0, 0, 0),
            (CANCEL_RETRY, 0, 0, 0),
        ] {
            assert_eq!(session_step(BOUND, event, generation, token, flags), -1);
        }
        let max = i32::MAX;
        let state = (i64::from(max) << GENERATION_SHIFT) | ACTIVE | WAITING;
        let armed = session_step(state, ARM_RETRY, max, MAX_TOKEN, 0);
        assert_eq!(armed, ((state | RETRY) << 4) | 6);
        assert_eq!(session_step(state, RESTART, max, 0, 0), -1);
        assert_eq!(session_step(state, STOP, max, 0, 0), -1);
    }
}

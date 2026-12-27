//! Navigation prompt policy snapshots. The audio worker retains all packets, PCM and timers.

const OFFER: i32 = 1;
const REPAIR: i32 = 2;
const FLUSH: i32 = 3;
const EMIT: i32 = 4;
const CONCEAL: i32 = 5;
const DEADLINE: i32 = 6;
const DRAIN: i32 = 7;
const RECENT_LOSS: i32 = 8;
const OFFER_AND_EMIT: i32 = 9;

const DELIVER: i64 = 0;
const HOLD: i64 = 1;
const DUPLICATE: i64 = 2;
const MAX_FRAME_BYTES: i64 = 16_384;
const MAX_CONCEAL_PACKETS: i64 = 10;
const SHORT_GAP_PACKETS: i64 = 3;
const DRAIN_NS: i64 = 40_000_000;
const DEADLINE_NS: i64 = 480_000_000;
const LOSS_WINDOW_MS: i64 = 30_000;

// Expected -1 denotes the first packet. All other sequences are unsigned 16-bit RTP values.
fn sequence(kind: i32, expected: i64, received: i64) -> i64 {
    let delta = if expected == -1 {
        0
    } else {
        (received as u16).wrapping_sub(expected as u16)
    };
    if kind != EMIT {
        let action = match delta {
            1 => HOLD,
            0xffc0..=0xffff => DUPLICATE,
            _ => DELIVER,
        };
        if kind == OFFER || action != DELIVER {
            return action;
        }
    }
    // Count only forward gaps. Upper bits hold the gap, low 16 the next expected sequence.
    let gap = if delta < 0x8000 { delta } else { 0 };
    let delivery = (i64::from(gap) << 16) | i64::from((received as u16).wrapping_add(1));
    if kind == OFFER_AND_EMIT {
        delivery << 2
    } else {
        delivery
    }
}

/// Signed ages come from one clock reading in the caller. All unused fields must be zero.
/// REPAIR compares expected and received sequences, age and timeout. FLUSH takes age,
/// timeout and an ending flag. DRAIN takes elapsed time, pending bytes and an empty flag.
/// RECENT_LOSS takes milliseconds and a prior-loss flag. Other times are nanoseconds.
pub fn decide(kind: i32, flags: i32, a: i64, b: i64, c: i64, d: i64) -> i64 {
    match (kind, flags, a, b, c, d) {
        (OFFER | EMIT | OFFER_AND_EMIT, 0, -1..=65535, 0..=65535, 0, 0) => sequence(kind, a, b),
        (REPAIR, 0, 0..=65535, 0..=65535, _, 0..) => i64::from(a == b && c <= d),
        (FLUSH, 0 | 1, _, 0.., 0, 0) => i64::from(flags == 1 || a >= b),
        (CONCEAL, 0, _, 0..=MAX_FRAME_BYTES, 0, 0) if i32::try_from(a).is_ok() && b % 2 == 0 => {
            // a = missing packet count, b = aligned size of the last frame.
            // Upper bits are the emitted count. Bit 0 selects the short-gap fade.
            if a <= 0 || b == 0 {
                return 0;
            }
            (a.min(MAX_CONCEAL_PACKETS) << 1) | i64::from(a <= SHORT_GAP_PACKETS)
        }
        (DEADLINE, 0, _, 0, 0, 0) => i64::from(a >= DEADLINE_NS),
        (DRAIN, 0 | 1, _, 0.., 0, 0) => i64::from(flags == 1 && b == 0 && a >= DRAIN_NS),
        (RECENT_LOSS, 0, 0, 0, 0, 0) => 0,
        (RECENT_LOSS, 1, _, 0, 0, 0) => i64::from((0..LOSS_WINDOW_MS).contains(&a)),
        _ => -1,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rtp_wrap_duplicate_window_and_half_range_are_distinct() {
        assert_eq!(decide(OFFER, 0, -1, 1, 0, 0), DELIVER);
        assert_eq!(decide(EMIT, 0, -1, 65535, 0, 0), 0);
        assert_eq!(decide(OFFER, 0, 65535, 0, 0, 0), HOLD);
        assert_eq!(decide(EMIT, 0, 65535, 0, 0, 0), (1 << 16) | 1);
        assert_eq!(decide(OFFER, 0, 0, 65535, 0, 0), DUPLICATE);
        assert_eq!(decide(OFFER, 0, 0, 65472, 0, 0), DUPLICATE);
        assert_eq!(decide(OFFER, 0, 0, 65471, 0, 0), DELIVER);
        assert_eq!(decide(EMIT, 0, 0, 65471, 0, 0), 65472);
        assert_eq!(decide(EMIT, 0, 0, 32767, 0, 0), (32767 << 16) | 32768);
        assert_eq!(decide(EMIT, 0, 0, 32768, 0, 0), 32769);
    }

    #[test]
    fn combined_navigation_preserves_all_sequence_distances() {
        for expected in [-1, 0, 17, 65535] {
            for seq in 0..=65535 {
                let action = decide(OFFER, 0, expected, seq, 0, 0);
                let packed = decide(OFFER_AND_EMIT, 0, expected, seq, 0, 0);
                assert_eq!(packed & 3, action);
                if action == DELIVER {
                    assert_eq!(packed >> 2, decide(EMIT, 0, expected, seq, 0, 0));
                } else {
                    assert_eq!(packed, action);
                }
            }
        }
        assert_eq!(decide(OFFER_AND_EMIT, 0, 0, 65536, 0, 0), -1);
    }

    #[test]
    fn at_the_limit_an_arriving_pair_repairs_but_a_timer_releases() {
        for hold in [0, 10_000_000, 32_000_000] {
            assert_eq!(decide(REPAIR, 0, 9, 9, hold, hold), 1);
            assert_eq!(decide(REPAIR, 0, 9, 9, hold + 1, hold), 0);
            assert_eq!(decide(REPAIR, 0, 9, 10, 0, hold), 0);
            assert_eq!(decide(FLUSH, 0, hold - 1, hold, 0, 0), 0);
            assert_eq!(decide(FLUSH, 0, hold, hold, 0, 0), 1);
            assert_eq!(decide(FLUSH, 1, 0, hold, 0, 0), 1);
        }
    }

    #[test]
    fn concealment_needs_a_frame_and_limits_long_gaps() {
        assert_eq!(decide(CONCEAL, 0, 3, 0, 0, 0), 0);
        for (missing, result) in [(-1, 0), (0, 0), (1, 3), (3, 7), (4, 8), (10, 20), (11, 20)] {
            assert_eq!(decide(CONCEAL, 0, missing, 2, 0, 0), result);
        }
        assert_eq!(
            decide(CONCEAL, 0, i32::MAX.into(), MAX_FRAME_BYTES, 0, 0),
            20
        );
    }

    #[test]
    fn draining_and_deadline_are_separate_and_loss_uses_milliseconds() {
        assert_eq!(decide(DRAIN, 1, 39_999_999, 0, 0, 0), 0);
        assert_eq!(decide(DRAIN, 1, 40_000_000, 0, 0, 0), 1);
        assert_eq!(decide(DRAIN, 0, 40_000_000, 0, 0, 0), 0);
        assert_eq!(decide(DRAIN, 1, 40_000_000, 1, 0, 0), 0);
        assert_eq!(decide(DEADLINE, 0, 479_999_999, 0, 0, 0), 0);
        assert_eq!(decide(DEADLINE, 0, 480_000_000, 0, 0, 0), 1);
        assert_eq!(decide(RECENT_LOSS, 0, 0, 0, 0, 0), 0);
        for (age, active) in [(-1, 0), (0, 1), (29_999, 1), (30_000, 0)] {
            assert_eq!(decide(RECENT_LOSS, 1, age, 0, 0, 0), active);
        }
    }

    #[test]
    fn rejects_unknown_fields_out_of_range_inputs_and_unaligned_frame_sizes() {
        assert_eq!(decide(10, 0, 0, 0, 0, 0), -1);
        assert_eq!(decide(OFFER, 0, -2, 0, 0, 0), -1);
        assert_eq!(decide(EMIT, 0, 0, 65536, 0, 0), -1);
        assert_eq!(decide(REPAIR, 0, -1, 0, 0, 0), -1);
        assert_eq!(decide(FLUSH, 0, 0, -1, 0, 0), -1);
        assert_eq!(decide(CONCEAL, 0, 1, 3, 0, 0), -1);
        assert_eq!(decide(CONCEAL, 0, 1, 16386, 0, 0), -1);
        assert_eq!(decide(CONCEAL, 0, i64::MAX, 2, 0, 0), -1);
        assert_eq!(decide(DEADLINE, 0, 0, 0, 1, 0), -1);
        assert_eq!(decide(DRAIN, 2, 0, 0, 0, 0), -1);
        assert_eq!(decide(RECENT_LOSS, 0, 1, 0, 0, 0), -1);
    }
}

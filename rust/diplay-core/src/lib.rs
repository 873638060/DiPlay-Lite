//! Deterministic media and recovery policies. No wall clock, I/O, Android state or payloads.
#![forbid(unsafe_code)]

mod guards;
mod media;
mod navigation;
mod presentation;
pub mod protocol;
pub use media::decide as media_decision;
mod retry;
mod session;
mod tcp;

pub use session::session_step;

/// Recovery ABI 1: Kotlin supplies pre-event state, never its own decision.
/// Results are policy-specific, with -1 reserved for invalid input.
pub fn recovery(kind: i32, flags: i32, now: i64, a: i64, b: i64, c: i64, d: i64) -> i64 {
    match kind {
        0 if (flags, now, a, b, c, d) == (0, 0, 0, 0, 0, 0) => 1,
        1..=9 => retry::decide(kind, flags, now, a, b, c, d),
        10..=29 => guards::decide(kind, flags, now, a, b, c, d),
        30..=39 => tcp::decide(kind, flags, now, a, b, c, d),
        // Owner, generation, menu, stopping, resetting, exhausted and already scheduled.
        40 if (0..=127).contains(&flags) && (now, a, b, c, d) == (0, 0, 0, 0, 0) => {
            if flags & 3 != 3 {
                0
            } else if flags & 4 != 0 {
                1
            } else if flags & 0x78 != 0 {
                2
            } else {
                3
            }
        }
        // An iAP tunnel needs a fixed recovery period. Other losses use bounded backoff.
        41 if a >= 0 && (now, b, c, d) == (0, 0, 0, 0) => match flags {
            0 => [2_000, 4_000, 8_000, 16_000, 30_000][a.min(4) as usize],
            1 => 15_000,
            _ => -1,
        },
        _ => -1,
    }
}

pub const LONG_READ_NS: i64 = 250_000_000;

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct Observation {
    pub next: Option<u16>,
    pub missing: u16,
    pub late: bool,
    pub long_read: bool,
}

/// Sequence gaps count forward jumps, never proof of permanent loss.
/// At half the sequence space prefer a late packet over a huge false gap.
pub fn receive(expected: Option<u16>, sequence: Option<u16>, read_ns: i64) -> Observation {
    let mut value = Observation {
        next: expected,
        long_read: read_ns >= LONG_READ_NS,
        ..Observation::default()
    };
    if let Some(seq) = sequence {
        let delta = seq.wrapping_sub(expected.unwrap_or(seq));
        if delta < 0x8000 {
            value.next = Some(seq.wrapping_add(1));
            value.missing = delta;
        } else {
            value.late = true;
        }
    }
    value
}

/// Compare like-clock differences, not absolute timestamps across devices.
/// Matches the Kotlin peak metric which ignores excess below 50 ms.
pub fn frame_excess(source_prev: i64, source: i64, arrival_prev: i64, arrival: i64) -> i64 {
    if source_prev <= 0 || arrival_prev <= 0 || arrival < arrival_prev {
        return 0;
    }
    let Some(source_gap @ 1..=10_000_000_000) = source.checked_sub(source_prev) else {
        return 0;
    };
    let excess = arrival - arrival_prev - source_gap;
    if excess >= 50_000_000 {
        excess
    } else {
        0
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recovery_gate_and_delay_boundaries() {
        assert_eq!(recovery(0, 0, 0, 0, 0, 0, 0), 1);
        assert_eq!(recovery(40, 3, 0, 0, 0, 0, 0), 3);
        for mask in [8, 16, 32, 64] {
            assert_eq!(recovery(40, mask | 3, 0, 0, 0, 0, 0), 2);
            assert_eq!(recovery(40, mask | 7, 0, 0, 0, 0, 0), 1);
            assert_eq!(recovery(40, mask | 5, 0, 0, 0, 0, 0), 0);
        }
        assert_eq!(recovery(41, 1, 0, i64::MAX, 0, 0, 0), 15_000);
        assert_eq!(recovery(41, 0, 0, i64::MAX, 0, 0, 0), 30_000);
        assert_eq!(recovery(41, 0, 0, -1, 0, 0, 0), -1);
        assert_eq!(recovery(40, 128, 0, 0, 0, 0, 0), -1);
        assert_eq!(recovery(42, 0, 0, 0, 0, 0, 0), -1);
    }

    #[test]
    fn first_packet_wrap_duplicate_and_long_read() {
        let a = receive(None, Some(65535), LONG_READ_NS - 1);
        assert_eq!(a.next, Some(0));
        assert!(!a.long_read);
        let b = receive(a.next, Some(65535), LONG_READ_NS);
        assert_eq!(
            b,
            Observation {
                next: Some(0),
                late: true,
                long_read: true,
                missing: 0
            }
        );
        let c = receive(b.next, Some(2), 310_000_000);
        assert_eq!((c.next, c.missing, c.long_read), (Some(3), 2, true));
        assert_eq!(receive(c.next, None, 0).next, Some(3));
    }

    #[test]
    fn every_delta_including_half_range() {
        let start = 65000u16;
        for offset in 0..=u16::MAX {
            let seq = start.wrapping_add(offset);
            let r = receive(Some(start), Some(seq), 0);
            assert_eq!(r.late, offset >= 32768);
            assert_eq!(r.missing, if r.late { 0 } else { offset });
            assert_eq!(
                r.next,
                Some(if r.late { start } else { seq.wrapping_add(1) })
            );
        }
    }

    #[test]
    fn frame_clocks_are_independent_and_invalid_samples_are_ignored() {
        let s = 900_000_000_000;
        assert_eq!(frame_excess(s, s + 1, 5, 50_000_005), 0);
        assert_eq!(frame_excess(s, s + 1, 5, 50_000_006), 50_000_000);
        assert_eq!(frame_excess(s, s + 10_000_000_001, 5, 20_000_000_000), 0);
        assert_eq!(frame_excess(s, i64::MIN, 5, i64::MAX), 0);
        assert_eq!(frame_excess(1, 2, 8, 7), 0);
        assert_eq!(frame_excess(0, 1, 8, i64::MAX), 0);
    }
}

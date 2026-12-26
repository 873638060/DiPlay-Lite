//! Numeric observations. The parser and media queues keep ownership of all payloads.
use crate::protocol::{iap2, rtsp};

pub fn decide(kind: i32, flags: i32, a: i64, b: i64, c: i64, d: i64) -> i64 {
    match kind {
        0 if (flags, a, b, c, d) == (0, 0, 0, 0, 0) => 1,
        1..=19 => crate::navigation::decide(kind, flags, a, b, c, d),
        20..=59 => crate::presentation::decide(kind, flags, a, b, c, d),
        60 | 61 if flags == 0 && d == 0 => {
            let (Ok(seq), Ok(prev), Ok(window)) =
                (u8::try_from(a), u8::try_from(b), u8::try_from(c))
            else {
                return -1;
            };
            if kind == 60 {
                (i64::from(iap2::sequence_distance(seq, prev)) << 1)
                    | i64::from(iap2::accepts_sequence(seq, prev, window))
            } else {
                i64::from(iap2::accepts_ack(seq, prev, window))
            }
        }
        62 if flags == 0
            && (c, d) == (0, 0)
            && (0..=i64::from(i32::MAX)).contains(&a)
            && (0..=i64::from(i32::MAX)).contains(&b) =>
        {
            i64::from(rtsp::body_complete(a as usize, b as usize))
        }
        _ => -1,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sequence_wrap_ack_slack_and_remaining_bytes() {
        assert_eq!(decide(60, 0, 0, 255, 4, 0), 3);
        assert_eq!(decide(60, 0, 14, 0, 4, 0), 29);
        assert_eq!(decide(60, 0, 15, 0, 4, 0), 30);
        assert_eq!(decide(61, 0, 14, 0, 4, 0), 0);
        assert_eq!(decide(61, 0, 15, 0, 4, 0), 1);
        assert_eq!(decide(62, 0, 0, 0, 0, 0), 1);
        assert_eq!(decide(62, 0, 1, i64::from(i32::MAX), 0, 0), 0);
        for kind in 60..=62 {
            assert_eq!(decide(kind, 0, -1, 0, 0, 0), -1);
            assert_eq!(decide(kind, 0, 0, i64::MAX, 0, 0), -1);
            assert_eq!(decide(kind, 1, 0, 0, 0, 0), -1);
        }
    }
}

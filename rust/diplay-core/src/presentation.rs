//! Presentation decisions from primitive snapshots. Kotlin owns the queues, codec and event socket.

const FRAME_OFFER: i32 = 20;
const FRAME_AGE: i32 = 21;
const REFERENCE: i32 = 22;
const BURST_INPUT: i32 = 23;
const BURST_SKIP: i32 = 24;
const PAYLOAD_OFFER: i32 = 25;
const TOUCH_SUBMIT: i32 = 40;
const TOUCH_TAKE: i32 = 41;
const MAX_INT: i64 = i32::MAX as i64;

/// Return -1 for malformed snapshots. Unused fields must be zero.
pub fn decide(kind: i32, flags: i32, a: i64, b: i64, c: i64, d: i64) -> i64 {
    match kind {
        // flags = byte budget, a/b = queued frames/limit, c/d = queued/incoming bytes.
        FRAME_OFFER => {
            let budget = i64::from(flags);
            if !(1..=MAX_INT).contains(&b)
                || !(0..=b).contains(&a)
                || !(0..=budget).contains(&c)
                || !(0..=MAX_INT).contains(&d)
            {
                return -1;
            }
            if d > budget {
                2 // discard old frames, signal resync, reject this frame
            } else {
                i64::from(a == b || d > budget - c) // resync before accepting
            }
        }
        // nanoTime samples a = now, b = received. Equality with the age limit c is allowed.
        FRAME_AGE if flags == 0 && c >= 0 && d == 0 => i64::from(a.wrapping_sub(b) > c),
        // Bit 0 requires a keyframe. Bit 1 is the scan result, only available when required.
        REFERENCE if matches!(flags, 0 | 1 | 3) && [a, b, c, d] == [0; 4] => {
            i64::from(flags & 1 == 0 || flags & 2 != 0)
        }
        // a = inter-input gap in ms. Zero leaves the old budget intact.
        BURST_INPUT if flags == 0 && a >= 0 && [b, c, d] == [0; 3] => {
            if a >= 250 {
                (200 << 8) | 2 // window in ms and new skip budget in the low byte
            } else {
                0
            }
        }
        // flags = skips left, a/b = now/exclusive end (ms), c = newer inputs, d = ms since shown.
        BURST_SKIP if (0..=2).contains(&flags) && (0..=MAX_INT).contains(&c) => {
            i64::from(flags > 0 && a < b && c >= 2 && (0..12).contains(&d))
        }
        // Bits 0/1 = closed/timeout exhausted. a = free slots, b/c/d = limit/used/item bytes.
        PAYLOAD_OFFER => {
            if flags & !3 != 0
                || !(0..=MAX_INT).contains(&a)
                || !(0..=MAX_INT).contains(&b)
                || !(0..=b).contains(&c)
                || i32::try_from(d).is_err()
            {
                return -1;
            }
            if flags & 1 != 0 || !(0..=b).contains(&d) {
                2 // closed or bad sizeOf result
            } else if a > 0 && c + d <= b {
                0 // admit even with a zero timeout
            } else if flags & 2 != 0 {
                2 // timed out
            } else {
                1 // await space, then re-evaluate
            }
        }
        // flags = pending, a/b = previous/current counts (-1 on first submit), c = down count,
        // d = number of changed ordered (id, down) pairs when counts match. No coordinates.
        TOUCH_SUBMIT => {
            if !(0..=1).contains(&flags)
                || !(-1..=MAX_INT).contains(&a)
                || !(0..=MAX_INT).contains(&b)
                || !(0..=b).contains(&c)
                || !(0..=b).contains(&d)
                || (a != b && d != 0)
                || (a <= 0 && flags != 0)
            {
                return -1;
            }
            if a != b || c == 0 || d != 0 {
                0 // transition, send now
            } else {
                1 + i64::from(flags) // 1 schedule, 2 replace pending coordinates
            }
        }
        // flags = pending, a/b = callback/current generation. A stale callback cannot consume.
        TOUCH_TAKE if (0..=1).contains(&flags) && a >= 0 && b >= 0 && c == 0 && d == 0 => {
            if a != b {
                0
            } else {
                1 + i64::from(flags) // 1 empty, 2 consume
            }
        }
        _ => -1,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn byte_and_frame_limits_have_distinct_equality_rules() {
        let frame = |n, used, size| decide(FRAME_OFFER, 8, n, 2, used, size);
        assert_eq!(frame(1, 5, 3), 0);
        assert_eq!(frame(1, 5, 4), 1);
        assert_eq!(frame(2, 0, 1), 1);
        assert_eq!(frame(2, 8, 9), 2);
        assert_eq!(decide(FRAME_OFFER, i32::MAX, 1, 2, MAX_INT, MAX_INT), 1);
    }

    #[test]
    fn age_wraps_as_jvm_nano_time_and_references_need_random_access() {
        let stale = |now| decide(FRAME_AGE, 0, now, i64::MAX - 2, 3, 0);
        assert_eq!(stale(i64::MIN), 0);
        assert_eq!(stale(i64::MIN + 1), 1);
        assert_eq!(decide(REFERENCE, 0, 0, 0, 0, 0), 1);
        assert_eq!(decide(REFERENCE, 1, 0, 0, 0, 0), 0);
        assert_eq!(decide(REFERENCE, 3, 0, 0, 0, 0), 1);
    }

    #[test]
    fn wireless_skip_needs_all_four_conditions() {
        assert_eq!(decide(BURST_INPUT, 0, 249, 0, 0, 0), 0);
        assert_eq!(decide(BURST_INPUT, 0, 250, 0, 0, 0), 51202);
        let skip = |left, now, newer, age| decide(BURST_SKIP, left, now, 500, newer, age);
        assert_eq!(skip(2, 499, 2, 11), 1);
        assert_eq!(skip(1, 499, 2, 0), 1);
        assert_eq!(skip(0, 499, 2, 11), 0);
        assert_eq!(skip(2, 500, 2, 11), 0);
        assert_eq!(skip(2, 499, 1, 11), 0);
        assert_eq!(skip(2, 499, 2, -1), 0);
        assert_eq!(skip(2, 499, 2, 12), 0);
    }

    #[test]
    fn payload_may_wait_only_if_the_item_can_ever_fit() {
        let offer = |flags, free, size| decide(PAYLOAD_OFFER, flags, free, 8, 3, size);
        assert_eq!(offer(2, 1, 5), 0);
        assert_eq!(offer(0, 0, 5), 1);
        assert_eq!(offer(0, 1, 6), 1);
        assert_eq!(offer(2, 1, 6), 2);
        assert_eq!(offer(1, 1, 5), 2);
        assert_eq!(offer(0, 1, 9), 2);
    }

    #[test]
    fn transitions_cancel_coalescing_and_old_callbacks_leave_new_moves_alone() {
        let submit = |pending, old, new, down, changes| {
            decide(TOUCH_SUBMIT, pending, old, new, down, changes)
        };
        assert_eq!(submit(0, -1, 1, 1, 0), 0);
        assert_eq!(submit(0, 1, 1, 1, 0), 1);
        assert_eq!(submit(1, 1, 1, 1, 0), 2);
        assert_eq!(submit(1, 1, 2, 2, 0), 0);
        assert_eq!(submit(1, 2, 2, 2, 2), 0);
        assert_eq!(submit(0, 1, 1, 0, 0), 0);
        assert_eq!(decide(TOUCH_TAKE, 1, 2, 4, 0, 0), 0);
        assert_eq!(decide(TOUCH_TAKE, 1, 4, 4, 0, 0), 2);
        assert_eq!(decide(TOUCH_TAKE, 0, 4, 4, 0, 0), 1);
    }

    #[test]
    fn invalid_snapshots_and_reserved_fields_fail_closed() {
        assert_eq!(decide(19, 0, 0, 0, 0, 0), -1);
        assert_eq!(decide(FRAME_OFFER, -1, 0, 1, 0, 0), -1);
        assert_eq!(decide(FRAME_AGE, 0, 0, 0, -1, 0), -1);
        assert_eq!(decide(REFERENCE, 2, 0, 0, 0, 0), -1);
        assert_eq!(decide(BURST_INPUT, 0, 250, 0, 0, 1), -1);
        assert_eq!(decide(BURST_SKIP, 3, 0, 0, 0, 0), -1);
        assert_eq!(decide(PAYLOAD_OFFER, 0, 1, 1, i64::MAX, 1), -1);
        assert_eq!(decide(TOUCH_SUBMIT, 1, 1, 1, 2, 0), -1);
        assert_eq!(decide(TOUCH_TAKE, 1, 1, 1, 1, 0), -1);
    }
}

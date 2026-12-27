//! Accelerated virtual clock. This never represents elapsed device time.
use diplay_core::protocol::{
    iap2::{Action, Link, Reason, State},
    rtsp::{Error, Framer},
};
use diplay_core::{frame_excess, receive};
use std::time::Instant;

const REQUEST: &[u8] = b"POST /modesChanged RTSP/1.0\r\nContent-Length: 4\r\n\r\nabcd";

fn fault_cycle(now: u64, mode: u64) {
    let mut link = Link::start(false, now);
    assert_eq!(link.poll(), Some(Action::Marker));
    assert!(link.initiate_if_detecting(now + 1));
    let reason = match mode % 3 {
        0 => {
            for i in 1..=21 {
                link.advance(now + 1 + i * 500);
            }
            Reason::NoSync
        }
        1 => {
            link.feed(now + 10, &[0xff, 0x5a]);
            link.close();
            Reason::Truncated
        }
        _ => {
            link.close();
            Reason::Eof
        }
    };
    // Long-delayed input and duplicated shutdown must not restart the old connection.
    link.advance(now + 50_000);
    link.feed(now + 50_001, &[1]);
    link.close();
    assert_eq!(link.state(), State::Dead(reason));
    assert_eq!(link.deadline(), None);
    assert_eq!(link.unacknowledged(), (0, 0));
    assert_eq!(link.poll(), Some(Action::Dead(reason)));
    assert_eq!(link.poll(), None);
    assert!(!link.writable());

    let mut broken = Framer::default();
    broken
        .feed(now, &REQUEST[..REQUEST.len() - 1], |_| panic!())
        .unwrap();
    if mode % 2 == 0 {
        broken.advance(now + 29_999).unwrap();
        assert_eq!(broken.advance(now + 30_000), Err(Error::Timeout));
    } else {
        assert_eq!(broken.close(), Err(Error::TruncatedBody(1)));
    }
    assert!(broken.feed(now + 31_000, REQUEST, |_| panic!()).is_err());
}

fn run(seconds: u64) {
    let mut framer = Framer::default();
    let mut requests = 0;
    let mut expected = Some(65_530_u16);
    let mut last_arrival_ns = 1_000_000_000;
    let mut last_send_ns = last_arrival_ns;
    for second in 0..seconds {
        let now = second * 1000;
        if second % 60 == 0 {
            fault_cycle(now, second / 60);
        }
        let split = second as usize % (REQUEST.len() + 1);
        let mut accept = |msg: diplay_core::protocol::rtsp::Message| {
            assert_eq!(msg.body_bytes, 4);
            assert_eq!(msg.path, "/modesChanged");
            requests += 1;
        };
        framer.feed(now, &REQUEST[..split], &mut accept).unwrap();
        framer
            .feed(now + 999, &REQUEST[split..], &mut accept)
            .unwrap();
        assert_eq!(requests, second + 1);
        for i in 0..50 {
            let late = i == 35 && second % 7 == 0;
            let gap = if i == 0 && second % 15 == 0 { 3 } else { 0 };
            let seq = expected
                .unwrap()
                .wrapping_add(gap)
                .wrapping_sub(u16::from(late));
            let read = receive(expected, Some(seq), if gap > 0 { 250_000_000 } else { 0 });
            assert_eq!(
                (read.missing, read.late, read.long_read),
                (gap, late, gap > 0)
            );
            if !late {
                expected = Some(seq.wrapping_add(1));
            }
            assert_eq!(read.next, expected);
        }
        // One delayed frame followed by nine short intervals at the same source rate.
        for i in 0..30 {
            let send = last_send_ns + 33_333_333;
            let delay = if second % 15 == 0 {
                (9_i64 - i).max(0) * 25_000_000
            } else {
                0
            };
            let arrival = send + delay;
            assert_eq!(
                frame_excess(last_send_ns, send, last_arrival_ns, arrival),
                if delay == 225_000_000 { delay } else { 0 }
            );
            last_arrival_ns = arrival;
            last_send_ns = send;
        }
    }
    framer.close().unwrap();
    println!(
        "virtual_seconds={seconds} reads={} frames={} rtsp={requests} link_teardowns={} failures=0",
        seconds * 50,
        seconds * 30,
        seconds.div_ceil(60)
    );
}

fn main() {
    let start = Instant::now();
    run(12 * 3600);
    println!("elapsed_ms={}", start.elapsed().as_millis());
}

#[test]
fn every_split_and_all_teardown_paths() {
    run(180);
}

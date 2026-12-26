//! Synthetic transport fixtures. No live session data.
use super::iap2::{Action, Link, Packet, Reason, SendError, State};
use super::rtsp::{Error, Framer};
use super::wire::{ACK, EACK, MARKER, RESET, SYN};

fn checksum(bytes: &[u8]) -> u8 {
    bytes.iter().fold(0u8, |sum, &b| sum.wrapping_sub(b))
}

fn frame(control: u8, sequence: u8, ack: u8, session: u8, payload: Option<&[u8]>) -> Vec<u8> {
    let size = payload.map_or(9, |p| p.len() + 10);
    let [hi, lo] = u16::try_from(size).unwrap().to_be_bytes();
    let mut data = vec![0xff, 0x5a, hi, lo, control, sequence, ack, session];
    data.push(checksum(&data));
    if let Some(bytes) = payload {
        data.extend_from_slice(bytes);
        data.push(checksum(bytes));
    }
    data
}

// Iap2LinkEngineFileTransferTest: window 8, max 4096, 2000/500 ms, 4/3, sessions 10 and 12.
const PEER: [u8; 16] = [1, 8, 16, 0, 7, 208, 1, 244, 4, 3, 10, 0, 2, 12, 1, 2];

fn sync(seq: u8, peer: &[u8]) -> Vec<u8> {
    frame(SYN | ACK, seq, 99, 0, Some(peer))
}

fn data(seq: u8) -> Vec<u8> {
    frame(0, seq, 0, 10, Some(&[1]))
}

fn drain(link: &mut Link) -> Vec<Action> {
    std::iter::from_fn(|| link.poll()).collect()
}

fn normal(seq: u8, peer: &[u8]) -> Link {
    let mut link = Link::start(true, 0);
    link.feed(1, &sync(seq, peer));
    assert_eq!(link.state(), State::Normal);
    assert!(link.writable());
    assert_eq!(
        drain(&mut link),
        [
            Action::Marker,
            Action::Synchronize { sequence: 99 },
            Action::Ack { through: seq }
        ]
    );
    link
}

fn delivery(seq: u8) -> Action {
    Action::Deliver(Packet {
        sequence: seq,
        session: 10,
        bytes: 1,
    })
}

#[test]
fn file_transfer_fixture_matches_every_fragment_boundary_and_coalesced_frames() {
    let datagram = [0x81, 4, 0, 0, 0, 0, 0, 0, 0, 5, 0, 2];
    let stream = [sync(1, &PEER), frame(ACK, 2, 99, 12, Some(&datagram))].concat();
    for split in 0..=stream.len() {
        let mut link = Link::start(true, 0);
        link.feed(1, &stream[..split]);
        link.feed(2, &stream[split..]);
        assert_eq!(
            drain(&mut link),
            [
                Action::Marker,
                Action::Synchronize { sequence: 99 },
                Action::Ack { through: 1 },
                Action::Deliver(Packet {
                    sequence: 2,
                    session: 12,
                    bytes: 12
                })
            ]
        );
        link.send(3, 12, 2).unwrap();
        assert_eq!(
            link.poll(),
            Some(Action::Send {
                packet: Packet {
                    sequence: 100,
                    session: 12,
                    bytes: 2
                },
                through: 2,
                retry: 0
            })
        );
        assert_eq!(link.unacknowledged(), (1, 2));
        assert_eq!(link.deadline(), Some(2003));
    }
}

#[test]
fn runs_marker_fallback_and_resend_deadlines_then_terminates_once() {
    let mut link = Link::start(false, 0);
    assert_eq!(link.unacknowledged(), (0, 0));
    assert!(!link.writable());
    assert_eq!(link.state(), State::Detecting);
    assert_eq!(link.poll(), Some(Action::Marker));
    link.advance(999);
    assert_eq!(link.poll(), None);
    link.advance(1000);
    assert_eq!(link.poll(), Some(Action::Marker));
    assert!(link.initiate_if_detecting(1100));
    for i in 1..=20 {
        link.advance(1100 + i * 500);
    }
    assert_eq!(
        drain(&mut link),
        vec![Action::Synchronize { sequence: 99 }; 21]
    );
    link.advance(11600);
    assert_eq!(link.deadline(), None);
    link.feed(11601, &sync(1, &PEER));
    link.close();
    assert_eq!(drain(&mut link), [Action::Dead(Reason::NoSync)]);
    let mut link = Link::start(false, 0);
    link.feed(1, &MARKER[..2]);
    assert!(!link.initiate_if_detecting(1));
    link.feed(2, &MARKER[2..]);
    assert_eq!(link.state(), State::Negotiating);
}

#[test]
fn reorder_wrap_duplicate_and_force_ack_at_eight() {
    let mut link = normal(254, &PEER);
    for seq in [0, 0, 1, 255] {
        link.feed(2, &data(seq));
    }
    assert_eq!(drain(&mut link), [delivery(255), delivery(0), delivery(1)]);
    assert_eq!(link.deadline(), Some(502));
    link.advance(501);
    assert_eq!(link.poll(), None);
    link.advance(502);
    assert_eq!(drain(&mut link), [Action::Ack { through: 1 }]);
    for seq in [1, 30, 9] {
        link.feed(503, &data(seq));
    }
    assert_eq!(
        drain(&mut link),
        [
            Action::Ack { through: 1 },
            Action::Ack { through: 1 },
            Action::ExtendedAck {
                through: 1,
                count: 7
            }
        ]
    );
    for seq in 2..9 {
        link.feed(504, &data(seq));
    }
    for seq in 2..=9 {
        assert_eq!(link.poll(), Some(delivery(seq)));
    }
    assert_eq!(link.poll(), Some(Action::Ack { through: 9 }));
    assert_eq!(link.deadline(), None);
}

#[test]
fn extended_ack_retains_deadline_and_fourth_attempt_closes() {
    let mut link = normal(1, &PEER);
    link.send(5, 10, 3).unwrap();
    link.send(6, 10, 4).unwrap();
    drain(&mut link);
    assert_eq!(link.deadline(), Some(2006));
    link.feed(10, &frame(ACK | EACK, 0, 100, 0, Some(&[101, 101, 100])));
    assert_eq!(link.unacknowledged(), (1, 4));
    for (retry, time) in [(1, 10), (2, 2006), (3, 4006)] {
        link.advance(time);
        assert_eq!(
            drain(&mut link),
            [Action::Send {
                packet: Packet {
                    sequence: 101,
                    session: 10,
                    bytes: 4
                },
                through: 1,
                retry
            }]
        );
    }
    link.advance(6006);
    assert_eq!(
        drain(&mut link),
        [Action::Dead(Reason::RetryExhausted(101))]
    );
    assert_eq!(link.deadline(), None);
    assert!(!link.writable());
}

#[test]
fn two_due_packets_then_cumulative_ack_and_empty_window() {
    let mut link = normal(1, &PEER);
    link.send(10, 10, 1).unwrap();
    link.send(20, 10, 2).unwrap();
    drain(&mut link);
    link.advance(2010);
    assert_eq!(link.poll(), None);
    link.advance(2020);
    assert_eq!(drain(&mut link).len(), 2);
    assert_eq!(link.deadline(), Some(4020));
    link.feed(2021, &frame(ACK, 0, 101, 0, None));
    assert_eq!(link.unacknowledged(), (0, 0));
    assert_eq!(link.deadline(), None);
}

#[test]
fn direct_send_and_queued_send_use_distinct_window_edges() {
    let mut link = normal(1, &PEER);
    for n in 1..=10 {
        link.send(2, 10, n).unwrap();
    }
    assert_eq!(link.unacknowledged(), (9, 45));
    assert!(!link.writable());
    link.feed(3, &frame(ACK, 0, 100, 0, None));
    assert_eq!(link.unacknowledged(), (8, 44));
    assert!(!link.writable());
    link.feed(4, &frame(ACK, 0, 101, 0, None));
    assert_eq!(link.unacknowledged(), (8, 52));
    assert!(link.writable());
}

#[test]
fn no_ack_mode_and_duplicate_extended_ack_cannot_create_unbounded_work() {
    let mut peer = PEER;
    peer[4..10].fill(0);
    let mut link = normal(1, &peer);
    for t in 1..=260 {
        link.send(t, 10, 0).unwrap();
        assert!(
            matches!(link.poll(),Some(Action::Send{packet:Packet{sequence,..},..}) if sequence==99u8.wrapping_add(t as u8))
        );
    }
    link.feed(261, &data(2));
    assert_eq!(drain(&mut link), [delivery(2)]);
    assert_eq!(link.deadline(), None);
    assert_eq!(link.unacknowledged(), (0, 0));
    peer[8] = 4;
    let mut link = normal(1, &peer);
    link.send(1, 10, 1).unwrap();
    link.advance(1);
    assert_eq!(link.state(), State::Dead(Reason::RetryExhausted(100)));
}

#[test]
fn corrupted_header_payload_and_noise_resynchronize_across_one_byte_reads() {
    let mut link = normal(1, &PEER);
    let mut bad_header = data(2);
    bad_header[8] ^= 1;
    let mut bad_payload = data(2);
    bad_payload[9] ^= 1;
    for b in [vec![1, 0xff, 0, 0xff], bad_header, bad_payload, data(2)].concat() {
        link.feed(2, &[b]);
    }
    assert_eq!(drain(&mut link), [delivery(2)]);
    link.feed(3, &frame(RESET | ACK, 0, 0, 0, None));
    assert_eq!(drain(&mut link), [Action::Dead(Reason::PeerReset)]);
}

#[test]
fn eof_in_header_or_body_is_terminal_and_never_dispatches_partial_data() {
    let packet = data(2);
    for end in 1..packet.len() {
        let mut link = normal(1, &PEER);
        link.feed(2, &packet[..end]);
        link.close();
        link.feed(3, &packet[end..]);
        assert_eq!(drain(&mut link), [Action::Dead(Reason::Truncated)]);
    }
    let mut link = Link::start(false, 0);
    link.close();
    link.advance(5000);
    assert_eq!(drain(&mut link), [Action::Dead(Reason::Eof)]);
}

#[test]
fn frame_limits_queue_caps_and_clock_guard() {
    let mut link = normal(1, &PEER);
    assert_eq!(link.send(2, 10, 4087), Err(SendError::TooLarge));
    link.send(2, 10, 4086).unwrap();
    link.advance(1);
    assert_eq!(link.state(), State::Dead(Reason::Clock));
    let mut link = Link::start(true, 0);
    link.send(1, 10, 4087).unwrap();
    link.feed(2, &sync(1, &PEER));
    assert_eq!(link.state(), State::Dead(Reason::PeerLimits));
    let mut link = Link::start(true, 0);
    for _ in 0..64 {
        link.send(1, 10, 1).unwrap();
    }
    assert_eq!(
        link.send(1, 10, 1),
        Err(SendError::Closed(Reason::QueueFull))
    );
    let mut peer = PEER;
    peer[1] = 80;
    let mut link = normal(0, &peer);
    for seq in 2..=66 {
        link.feed(2, &data(seq));
    }
    assert_eq!(link.state(), State::Dead(Reason::ReorderFull));
    let mut link = normal(1, &PEER);
    for _ in 0..257 {
        link.feed(2, &data(1));
    }
    assert_eq!(drain(&mut link), [Action::Dead(Reason::OutputFull)]);
    let mut peer = PEER;
    peer[2..4].fill(0xff);
    peer[8] = 0;
    let mut link = normal(1, &peer);
    for _ in 0..16 {
        link.send(2, 10, 65525).unwrap();
    }
    assert_eq!(
        link.send(2, 10, 65525),
        Err(SendError::Closed(Reason::OutputFull))
    );
    assert_eq!(
        Link::start(false, u64::MAX).state(),
        State::Dead(Reason::Clock)
    );
}

#[test]
fn fragmented_rtsp_and_http_pipeline_skip_binary_body_without_scanning_it() {
    // AirPlayModesChangedTest and ClusterContentTest request lines. Body is synthetic.
    let head = b"POST /modesChanged RTSP/1.0\r\nContent-Length: 6\r\n\r\n";
    let next = b"TEARDOWN * RTSP/1.0\r\n\r\n";
    let stream = [
        &head[..],
        b"\xff\r\n\r\n\x00",
        next,
        b"GET / HTTP/1.1\r\n\r\n",
    ]
    .concat();
    for chunk_size in 1..=stream.len() {
        let mut framer = Framer::default();
        let mut messages = Vec::new();
        for chunk in stream.chunks(chunk_size) {
            framer.feed(0, chunk, |m| messages.push(m)).unwrap();
        }
        framer.close().unwrap();
        assert_eq!(messages.len(), 3);
        assert_eq!(messages[0].method, "POST");
        assert_eq!(messages[0].path, "/modesChanged");
        assert_eq!(messages[0].header_bytes, head.len());
        assert_eq!(messages[0].body_bytes, 6);
        assert_eq!(messages[1].method, "TEARDOWN");
        assert_eq!(messages[1].path, "*");
        assert_eq!(messages[2].protocol, "HTTP/1.1");
    }
}

#[test]
fn kotlin_length_defaults_last_duplicate_and_signed_integer_bounds() {
    for (len, coerced) in [
        ("bad", true),
        ("2147483648", true),
        ("-1", true),
        ("+0", false),
        ("0", false),
    ] {
        let mut f = Framer::default();
        let mut frames = Vec::new();
        let request = format!(
            "OPTIONS\r\nignore\r\nCONTENT-LENGTH: 123\r\n Content-Length : {len}\t\r\n\r\n"
        );
        f.feed(0, request.as_bytes(), |m| frames.push(m)).unwrap();
        assert_eq!(frames.len(), 1);
        assert_eq!(frames[0].protocol, "RTSP/1.0");
        assert_eq!(frames[0].path, "");
        assert_eq!(frames[0].body_bytes, 0);
        assert_eq!(frames[0].coerced_length, coerced);
        assert_eq!(frames[0].length_fields, 2);
    }
}

#[test]
fn rtsp_truncation_is_not_a_completed_message_and_close_is_terminal() {
    for (fragment, expected) in [
        (&b"GET /\r\n\r"[..], Error::TruncatedHeader),
        (
            &b"POST / RTSP/1.0\r\nContent-Length: 3\r\n\r\nx"[..],
            Error::TruncatedBody(2),
        ),
    ] {
        let mut f = Framer::default();
        f.feed(1, fragment, |_| panic!("premature frame")).unwrap();
        assert_eq!(f.close(), Err(expected));
        assert_eq!(f.feed(2, b"xx", |_| panic!()), Err(expected));
    }
    let mut f = Framer::default();
    f.close().unwrap();
    f.close().unwrap();
    assert_eq!(f.feed(3, b"\r\n\r\n", |_| panic!()), Err(Error::Closed));
}

#[test]
fn rtsp_headers_and_bodies_are_bounded_and_one_byte_reads_cannot_extend_deadline() {
    let mut f = Framer::default();
    assert_eq!(
        f.feed(1, &vec![b'a'; 65537], |_| panic!()),
        Err(Error::HeaderLimit)
    );
    let mut f = Framer::default();
    assert_eq!(
        f.feed(1, b"GET /\r\nContent-Length: 4194305\r\n\r\n", |_| panic!()),
        Err(Error::BodyLimit)
    );
    let mut f = Framer::default();
    f.advance(90_000).unwrap();
    f.feed(90_000, b"X", |_| panic!()).unwrap();
    f.feed(119_999, b"Y", |_| panic!()).unwrap();
    assert_eq!(f.advance(120_000), Err(Error::Timeout));
    assert_eq!(Framer::default().feed(1, b"\r\n\r\n", |_| {}), Ok(()));
}

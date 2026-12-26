//! A metadata-only projection of Iap2LinkEngine for deterministic offline replay.
//! A pollable action describes an intended write or delivery, never a payload.

use super::wire::{Decoder, Frame, Limits, ACK, EACK, MARKER, RESET, SYN};
use std::collections::VecDeque;

const INITIAL_SEQUENCE: u8 = 99;
const ACK_SLACK: u16 = 10;
const MAX_QUEUE: usize = 64;
const MAX_PENDING_ACTIONS: usize = 256;
const MAX_OUTPUT_BYTES: usize = 1_048_576;
const MAX_PAYLOAD: u16 = u16::MAX - 10;
const MARKER_MS: u64 = 1_000;
const SYNC_MS: u64 = 500;
const MAX_SYNC_ATTEMPTS: u8 = 20;

pub fn sequence_distance(sequence: u8, previous: u8) -> u8 {
    sequence.wrapping_sub(previous)
}

/// Matches handleData's first gate. Buffered duplicates are filtered separately.
pub fn accepts_sequence(sequence: u8, previous: u8, window: u8) -> bool {
    let distance = sequence_distance(sequence, previous);
    distance != 0 && u16::from(distance) <= u16::from(window) + ACK_SLACK
}

/// True if handleAcknowledgement retires the first outstanding packet.
pub fn accepts_ack(sequence: u8, acknowledged: u8, max_acknowledgements: u8) -> bool {
    !accepts_sequence(sequence, acknowledged, max_acknowledgements)
}

#[derive(Debug, Copy, Clone, Eq, PartialEq)]
pub enum State {
    Detecting,
    Negotiating,
    Normal,
    Dead(Reason),
}

#[derive(Debug, Copy, Clone, Eq, PartialEq)]
pub enum Reason {
    Eof,
    Truncated,
    BadMarker,
    NoSync,
    PeerLimits,
    PeerReset,
    RetryExhausted(u8),
    QueueFull,
    ReorderFull,
    OutputFull,
    Clock,
}

#[derive(Debug, Copy, Clone, Eq, PartialEq)]
pub struct Packet {
    pub sequence: u8,
    pub session: u8,
    pub bytes: u16,
}

#[derive(Debug, Copy, Clone, Eq, PartialEq)]
pub enum Action {
    Marker,
    Synchronize {
        sequence: u8,
    },
    Ack {
        through: u8,
    },
    // Missing sequences are through+1 .. through+count, modulo 256.
    ExtendedAck {
        through: u8,
        count: u8,
    },
    Send {
        packet: Packet,
        through: u8,
        retry: u8,
    },
    Deliver(Packet),
    Dead(Reason),
}

impl Action {
    fn wire_bytes(self) -> usize {
        match self {
            Self::Marker => MARKER.len(),
            // 9 header + 10 fixed synchronization bytes + 3 descriptors + checksum.
            Self::Synchronize { .. } => 29,
            Self::Ack { .. } => 9,
            Self::ExtendedAck { count, .. } => 10 + usize::from(count),
            Self::Send { packet, .. } => 10 + usize::from(packet.bytes),
            Self::Deliver(_) | Self::Dead(_) => 0,
        }
    }
}

#[derive(Debug, Copy, Clone)]
struct Sent {
    packet: Packet,
    retries: u8,
    deadline: u64,
}

#[derive(Debug, Copy, Clone, Eq, PartialEq)]
pub enum SendError {
    TooLarge,
    Closed(Reason),
}

type Outcome = Result<(), Reason>;

pub struct Link {
    state: State,
    decoder: Decoder,
    marker: usize,
    bad_marker: bool,
    sync_attempts: u8,
    peer: Option<Limits>,
    now: u64,
    handshake_at: Option<u64>,
    ack_at: Option<u64>,
    retry_at: Option<u64>,
    sent: u8,
    sent_ack: u8,
    received: u8,
    received_ack: u8,
    ack_count: u8,
    sent_packets: VecDeque<Sent>,
    queued: VecDeque<Packet>,
    reorder: Vec<Packet>,
    actions: VecDeque<Action>,
    output_bytes: usize,
    writable: bool,
}

impl Link {
    /// Uses Kotlin's default local queue limits and maxOutgoingDelta = 0.
    pub fn start(wired_initiator: bool, now_ms: u64) -> Self {
        let mut link = Self {
            state: State::Detecting,
            decoder: Decoder::default(),
            marker: 0,
            bad_marker: false,
            sync_attempts: 0,
            peer: None,
            now: 0,
            handshake_at: None,
            ack_at: None,
            retry_at: None,
            sent: INITIAL_SEQUENCE,
            sent_ack: INITIAL_SEQUENCE,
            received: 0,
            received_ack: 0,
            ack_count: 0,
            sent_packets: VecDeque::new(),
            queued: VecDeque::new(),
            reorder: Vec::new(),
            actions: VecDeque::new(),
            output_bytes: 0,
            writable: false,
        };
        link.run(now_ms, |link| {
            link.emit(Action::Marker)?;
            link.handshake_at = Some(now_ms + MARKER_MS);
            if wired_initiator {
                link.negotiate()?;
            }
            Ok(())
        });
        link
    }

    pub fn state(&self) -> State {
        self.state
    }
    pub fn writable(&self) -> bool {
        self.writable
    }
    pub fn unacknowledged(&self) -> (usize, u64) {
        (
            self.sent_packets.len(),
            self.sent_packets
                .iter()
                .map(|p| u64::from(p.packet.bytes))
                .sum(),
        )
    }
    pub fn deadline(&self) -> Option<u64> {
        [self.handshake_at, self.ack_at, self.retry_at]
            .into_iter()
            .flatten()
            .min()
    }
    pub fn poll(&mut self) -> Option<Action> {
        let action = self.actions.pop_front()?;
        self.output_bytes -= action.wire_bytes();
        Some(action)
    }

    fn run(&mut self, now: u64, action: impl FnOnce(&mut Self) -> Outcome) {
        if matches!(self.state, State::Dead(_)) {
            return;
        }
        // Reserve the largest possible timeout so no timer can wrap.
        if now < self.now || now > i64::MAX as u64 - u64::from(u16::MAX) {
            self.terminate(Reason::Clock);
            return;
        }
        self.now = now;
        if let Err(reason) = action(self) {
            self.terminate(reason);
        }
    }

    fn terminate(&mut self, reason: Reason) {
        if matches!(self.state, State::Dead(_)) {
            return;
        }
        self.state = State::Dead(reason);
        self.writable = false;
        self.handshake_at = None;
        self.ack_at = None;
        self.retry_at = None;
        self.queued.clear();
        self.reorder.clear();
        self.sent_packets.clear();
        self.actions.clear();
        self.output_bytes = 0;
        self.actions.push_back(Action::Dead(reason));
    }

    pub fn close(&mut self) {
        self.terminate(if self.marker != 0 || self.decoder.partial() {
            Reason::Truncated
        } else {
            Reason::Eof
        });
    }

    fn emit(&mut self, action: Action) -> Outcome {
        let count = action.wire_bytes();
        if self.actions.len() >= MAX_PENDING_ACTIONS || count > MAX_OUTPUT_BYTES - self.output_bytes
        {
            return Err(Reason::OutputFull);
        }
        if count != 0 {
            self.ack_count = 0;
        }
        self.output_bytes += count;
        self.actions.push_back(action);
        Ok(())
    }

    pub fn initiate_if_detecting(&mut self, now_ms: u64) -> bool {
        if self.state != State::Detecting || self.marker != 0 {
            return false;
        }
        self.run(now_ms, Self::negotiate);
        self.state == State::Negotiating
    }

    fn negotiate(&mut self) -> Outcome {
        self.state = State::Negotiating;
        self.handshake_at = Some(self.now + SYNC_MS);
        self.emit(Action::Synchronize {
            sequence: self.sent,
        })
    }

    /// Feed synthetic link bytes, with any chunking. The decoder never stores session data.
    pub fn feed(&mut self, now_ms: u64, fragment: &[u8]) {
        self.run(now_ms, |link| {
            for &byte in fragment {
                if link.state == State::Detecting {
                    link.bad_marker |= MARKER[link.marker] != byte;
                    link.marker += 1;
                    if link.marker == MARKER.len() {
                        if link.bad_marker {
                            return Err(Reason::BadMarker);
                        }
                        link.marker = 0;
                        link.negotiate()?;
                    }
                } else if let Some(frame) = link.decoder.push(byte) {
                    link.process(frame)?;
                }
            }
            Ok(())
        });
    }

    fn process(&mut self, frame: Frame) -> Outcome {
        if frame.control & RESET != 0 {
            return Err(Reason::PeerReset);
        }
        if self.state == State::Negotiating && frame.control & SYN != 0 {
            if let Some(peer) = frame.limits() {
                self.peer = Some(peer);
                self.received = frame.sequence;
                self.received_ack = frame.sequence;
                self.ack()?;
            }
        }
        if frame.control & ACK != 0 {
            self.ack_count = self.ack_count.saturating_add(1);
            let peer = self.peer.ok_or(Reason::PeerLimits)?;
            if self.state == State::Negotiating {
                if peer.frame_bytes <= 10
                    || self.queued.iter().any(|p| p.bytes > peer.frame_bytes - 10)
                {
                    return Err(Reason::PeerLimits);
                }
                self.state = State::Normal;
                self.handshake_at = None;
                self.writable = true;
            }
            self.acknowledge(frame.ack, peer)?;
        }
        if self.state != State::Normal {
            return Ok(());
        }
        let peer = self.peer.ok_or(Reason::PeerLimits)?;
        if frame.control & EACK != 0 && frame.bytes.is_some() {
            for index in 0..self.sent_packets.len() {
                if frame.requests(self.sent_packets[index].packet.sequence) {
                    self.retransmit(index, peer, true)?;
                }
            }
        }
        if frame.control & !ACK == 0 {
            if let Some(bytes) = frame.bytes {
                self.receive(
                    Packet {
                        sequence: frame.sequence,
                        session: frame.session,
                        bytes,
                    },
                    peer,
                )?;
            }
        }
        if peer.ack_count != 0 && self.ack_count >= peer.ack_count {
            self.received_ack = self.received;
            self.ack()?;
        }
        Ok(())
    }

    fn ack(&mut self) -> Outcome {
        self.emit(Action::Ack {
            through: self.received,
        })
    }

    fn receive(&mut self, packet: Packet, peer: Limits) -> Outcome {
        let distance = sequence_distance(packet.sequence, self.received);
        if !accepts_sequence(packet.sequence, self.received, peer.window) {
            return self.ack();
        }
        if self.reorder.iter().any(|p| p.sequence == packet.sequence) {
            return Ok(());
        }
        if self.reorder.len() == MAX_QUEUE {
            return Err(Reason::ReorderFull);
        }
        self.reorder.push(packet);
        if distance > 1 {
            if distance >= peer.window {
                self.ack_at = None;
                self.emit(Action::ExtendedAck {
                    through: self.received,
                    count: distance - 1,
                })?;
            }
            return Ok(());
        }
        while let Some(index) = self
            .reorder
            .iter()
            .position(|p| p.sequence == self.received.wrapping_add(1))
        {
            let next = self.reorder.swap_remove(index);
            self.received = next.sequence;
            self.emit(Action::Deliver(next))?;
        }
        if peer.ack_count != 0 {
            if self.received.wrapping_sub(self.received_ack) >= peer.window.max(1) {
                self.ack_at = None;
                self.received_ack = self.received;
                self.ack()?;
            } else {
                self.ack_at = Some(self.now + u64::from(peer.ack_ms));
            }
        }
        Ok(())
    }

    /// Queue one metadata record. The actual session bytes stay with the platform.
    pub fn send(&mut self, now_ms: u64, session: u8, bytes: u16) -> Result<(), SendError> {
        if bytes > MAX_PAYLOAD
            || self
                .peer
                .is_some_and(|p| p.frame_bytes <= 10 || bytes > p.frame_bytes - 10)
        {
            return Err(SendError::TooLarge);
        }
        self.run(now_ms, |link| {
            let packet = Packet {
                sequence: 0,
                session,
                bytes,
            };
            if let Some(peer) = link.peer {
                // Kotlin admits a direct send at the window boundary, but drains
                // the backlog only strictly below the window.
                if link.state == State::Normal
                    && link.sent.wrapping_sub(link.sent_ack) <= peer.window
                {
                    return link.transmit(packet, peer);
                }
            }
            if link.queued.len() == MAX_QUEUE {
                return Err(Reason::QueueFull);
            }
            link.queued.push_back(packet);
            link.writable = false;
            Ok(())
        });
        match self.state {
            State::Dead(reason) => Err(SendError::Closed(reason)),
            _ => Ok(()),
        }
    }

    fn transmit(&mut self, mut packet: Packet, peer: Limits) -> Outcome {
        self.sent = self.sent.wrapping_add(1);
        packet.sequence = self.sent;
        self.ack_at = None;
        self.received_ack = self.received;
        self.emit(Action::Send {
            packet,
            through: self.received,
            retry: 0,
        })?;
        if peer.max_retries == 0 {
            self.sent_ack = self.sent;
        } else {
            if self.sent_packets.len() >= 255 {
                return Err(Reason::QueueFull);
            }
            let deadline = self.now + u64::from(peer.retransmit_ms);
            self.sent_packets.push_back(Sent {
                packet,
                retries: 0,
                deadline,
            });
            self.retry_at = Some(deadline);
        }
        Ok(())
    }

    fn acknowledge(&mut self, ack: u8, peer: Limits) -> Outcome {
        self.sent_ack = ack;
        self.retry_at = None;
        while let Some(front) = self.sent_packets.front() {
            if !accepts_ack(front.packet.sequence, ack, peer.ack_count) {
                self.retry_at = Some(front.deadline);
                break;
            }
            self.sent_packets.pop_front();
        }
        while sequence_distance(self.sent, self.sent_ack) < peer.window {
            let Some(packet) = self.queued.pop_front() else {
                break;
            };
            self.transmit(packet, peer)?;
            self.writable = true;
        }
        Ok(())
    }

    fn retransmit(&mut self, index: usize, peer: Limits, extended: bool) -> Outcome {
        let sent = &mut self.sent_packets[index];
        sent.retries += 1;
        if sent.retries == peer.max_retries {
            return Err(Reason::RetryExhausted(sent.packet.sequence));
        }
        if extended {
            self.ack_at = None;
            self.retry_at = Some(sent.deadline);
        } else {
            sent.deadline = self.now + u64::from(peer.retransmit_ms);
        }
        let action = Action::Send {
            packet: sent.packet,
            through: self.received,
            retry: sent.retries,
        };
        self.emit(action)
    }

    /// Call explicitly with a monotonic millisecond clock, as in advanceTime().
    pub fn advance(&mut self, now_ms: u64) {
        self.run(now_ms, |link| {
            if link.handshake_at.is_some_and(|t| t <= now_ms) {
                if link.state == State::Detecting {
                    link.emit(Action::Marker)?;
                    link.handshake_at = Some(now_ms + MARKER_MS);
                } else {
                    link.sync_attempts += 1;
                    if link.sync_attempts > MAX_SYNC_ATTEMPTS {
                        return Err(Reason::NoSync);
                    }
                    link.negotiate()?;
                }
            }
            if link.ack_at.is_some_and(|t| t <= now_ms) {
                link.ack_at = None;
                link.received_ack = link.received;
                link.ack()?;
            }
            while link.retry_at.is_some_and(|t| t <= now_ms) {
                let peer = link.peer.ok_or(Reason::PeerLimits)?;
                let Some((index, _)) = link
                    .sent_packets
                    .iter()
                    .enumerate()
                    .min_by_key(|(_, s)| s.deadline)
                else {
                    link.retry_at = None;
                    break;
                };
                let other = link
                    .sent_packets
                    .iter()
                    .enumerate()
                    .filter(|(i, _)| *i != index)
                    .map(|(_, s)| s.deadline)
                    .min();
                link.retransmit(index, peer, false)?;
                link.retry_at = other.or(Some(link.sent_packets[index].deadline));
            }
            Ok(())
        });
    }
}

//! Streaming link-frame decoder. Keep only the header, synchronization limits,
//! a rolling byte sum and (for extended ACKs) a 256-bit sequence set.

pub(crate) const MARKER: [u8; 6] = [0xff, 0x55, 2, 0, 0xee, 0x10];
pub(crate) const SYN: u8 = 0x80;
pub(crate) const ACK: u8 = 0x40;
pub(crate) const EACK: u8 = 0x20;
pub(crate) const RESET: u8 = 0x10;
const HEADER: usize = 9;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct Limits {
    pub window: u8,
    pub frame_bytes: u16,
    pub retransmit_ms: u16,
    pub ack_ms: u16,
    pub max_retries: u8,
    pub ack_count: u8,
}

#[derive(Default)]
pub(crate) struct Frame {
    pub control: u8,
    pub sequence: u8,
    pub ack: u8,
    pub session: u8,
    // None means no payload checksum. Some(0) is a zero-byte payload with a checksum.
    pub bytes: Option<u16>,
    sync: [u8; 10],
    missing: [u64; 4],
}

impl Frame {
    pub fn limits(&self) -> Option<Limits> {
        let p = self.sync;
        if self.bytes? < 10 || p[0] != 1 {
            return None;
        }
        Some(Limits {
            window: p[1],
            frame_bytes: u16::from_be_bytes([p[2], p[3]]),
            retransmit_ms: u16::from_be_bytes([p[4], p[5]]),
            ack_ms: u16::from_be_bytes([p[6], p[7]]),
            max_retries: p[8],
            ack_count: p[9],
        })
    }

    pub fn requests(&self, seq: u8) -> bool {
        self.missing[usize::from(seq / 64)] & (1u64 << (seq % 64)) != 0
    }
}

#[derive(Default)]
pub(crate) struct Decoder {
    header: [u8; HEADER],
    used: usize,
    frame: Frame,
    remaining: u16,
    sum: u8,
}

impl Decoder {
    pub fn partial(&self) -> bool {
        self.used != 0 || self.remaining != 0
    }

    pub fn push(&mut self, byte: u8) -> Option<Frame> {
        if self.remaining != 0 {
            self.remaining -= 1;
            self.sum = self.sum.wrapping_add(byte);
            if self.remaining == 0 {
                let frame = std::mem::take(&mut self.frame);
                return (self.sum == 0).then_some(frame);
            }
            if self.frame.control & SYN != 0 {
                let index = self.frame.bytes? - self.remaining;
                if let Some(slot) = self.frame.sync.get_mut(usize::from(index)) {
                    *slot = byte;
                }
            }
            if self.frame.control & EACK != 0 {
                self.frame.missing[usize::from(byte / 64)] |= 1u64 << (byte % 64);
            }
            return None;
        }
        // Keep a potential split prefix. A malformed complete header consumes nine bytes.
        if self.used == 0 && byte != 0xff {
            return None;
        }
        if self.used == 1 && byte != 0x5a {
            self.used = usize::from(byte == 0xff);
            return None;
        }
        self.header[self.used] = byte;
        self.used += 1;
        if self.used < HEADER {
            return None;
        }
        self.used = 0;
        let h = self.header;
        let length = u16::from_be_bytes([h[2], h[3]]);
        if length < HEADER as u16 || h.into_iter().fold(0u8, u8::wrapping_add) != 0 {
            return None;
        }
        let frame = Frame {
            control: h[4],
            sequence: h[5],
            ack: h[6],
            session: h[7],
            bytes: length.checked_sub(10),
            ..Frame::default()
        };
        self.remaining = length - HEADER as u16;
        if self.remaining == 0 {
            return Some(frame);
        }
        self.frame = frame;
        self.sum = 0;
        None
    }
}

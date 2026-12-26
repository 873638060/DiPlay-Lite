//! Offline incremental framing of synthetic RTSP/HTTP requests.
//! Keep a bounded header and count discarded body bytes, even across fragmented reads.
const HEADER_LIMIT: usize = 64 * 1024;
const BODY_LIMIT: usize = 4 * 1024 * 1024;
const PARTIAL_TIMEOUT_MS: u64 = 30_000;

/// Compare byte counts without adding the header offset to an untrusted length.
pub fn body_complete(available: usize, content_length: usize) -> bool {
    available >= content_length
}

#[derive(Debug, PartialEq, Eq)]
pub struct Message {
    pub method: String,
    pub path: String,
    pub protocol: String,
    pub header_bytes: usize,
    pub body_bytes: usize,
    /// Kotlin coerces negative, invalid and overflowing Content-Length to zero.
    pub coerced_length: bool,
    pub length_fields: usize,
}

impl Message {
    fn parse(header: &[u8]) -> Result<Self, Error> {
        // Kotlin decodes US-ASCII and splits the request line at most twice.
        let text: String = header[..header.len() - 4]
            .iter()
            .map(|&b| {
                if b.is_ascii() {
                    char::from(b)
                } else {
                    char::REPLACEMENT_CHARACTER
                }
            })
            .collect();
        let mut lines = text.split("\r\n");
        let mut request = lines.next().unwrap_or("").splitn(3, ' ');
        let mut last = None;
        let mut length_fields = 0;
        for line in lines {
            if let Some((name, value)) = line.split_once(':') {
                if name.trim().eq_ignore_ascii_case("content-length") {
                    last = Some(value.trim());
                    length_fields += 1;
                }
            }
        }
        let (body_bytes, coerced_length) = match last {
            None => (0, false),
            Some(value) => match value.parse::<i32>() {
                Ok(len) if len >= 0 => (len as usize, false),
                _ => (0, true),
            },
        };
        if body_bytes > BODY_LIMIT {
            return Err(Error::BodyLimit);
        }
        Ok(Self {
            method: request.next().unwrap_or("").to_owned(),
            path: request.next().unwrap_or("").to_owned(),
            protocol: request.next().unwrap_or("RTSP/1.0").to_owned(),
            header_bytes: header.len(),
            body_bytes,
            coerced_length,
            length_fields,
        })
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Error {
    HeaderLimit,
    BodyLimit,
    TruncatedHeader,
    TruncatedBody(usize),
    Clock,
    Timeout,
    Closed,
}

#[derive(Default)]
pub struct Framer {
    header: Vec<u8>,
    pending: Option<Message>,
    remaining: usize,
    started: Option<u64>,
    now: u64,
    terminal: Option<Error>,
}

impl Framer {
    fn fail(&mut self, error: Error) -> Result<(), Error> {
        self.header.clear();
        self.pending = None;
        self.started = None;
        self.remaining = 0;
        self.terminal = Some(error);
        Err(error)
    }

    /// No idle timeout. Partial messages have a fixed deadline from their first byte.
    pub fn advance(&mut self, now_ms: u64) -> Result<(), Error> {
        if let Some(error) = self.terminal {
            return Err(error);
        }
        if now_ms < self.now {
            return self.fail(Error::Clock);
        }
        self.now = now_ms;
        if self
            .started
            .is_some_and(|start| now_ms - start >= PARTIAL_TIMEOUT_MS)
        {
            return self.fail(Error::Timeout);
        }
        Ok(())
    }

    pub fn feed(
        &mut self,
        now_ms: u64,
        mut data: &[u8],
        mut emit: impl FnMut(Message),
    ) -> Result<(), Error> {
        self.advance(now_ms)?;
        while let Some((&byte, rest)) = data.split_first() {
            self.started.get_or_insert(now_ms);
            if self.pending.is_none() {
                if self.header.len() == HEADER_LIMIT {
                    return self.fail(Error::HeaderLimit);
                }
                self.header.push(byte);
                data = rest;
                if !self.header.ends_with(b"\r\n\r\n") {
                    continue;
                }
                let message = match Message::parse(&self.header) {
                    Ok(message) => message,
                    Err(error) => return self.fail(error),
                };
                self.header.clear();
                self.remaining = message.body_bytes;
                self.pending = Some(message);
            }
            if !body_complete(data.len(), self.remaining) {
                self.remaining -= data.len();
                break;
            }
            let consumed = self.remaining;
            self.remaining = 0;
            data = &data[consumed..];
            self.started = None;
            if let Some(done) = self.pending.take() {
                emit(done);
            }
        }
        Ok(())
    }

    /// A clean EOF is idempotent. Further input after EOF or failure is rejected.
    pub fn close(&mut self) -> Result<(), Error> {
        match self.terminal {
            Some(Error::Closed) => Ok(()),
            Some(error) => Err(error),
            None if self.remaining != 0 => self.fail(Error::TruncatedBody(self.remaining)),
            None if !self.header.is_empty() => self.fail(Error::TruncatedHeader),
            None => {
                self.terminal = Some(Error::Closed);
                Ok(())
            }
        }
    }
}

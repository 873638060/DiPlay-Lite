//! Replay a single synthetic stream, one metadata event per line.
use diplay_core::{frame_excess, receive, recovery, session_step};
use std::io::{self, BufRead};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    replay(io::stdin().lock())
}

fn replay(input: impl BufRead) -> Result<(), Box<dyn std::error::Error>> {
    let mut expected = None;
    let (mut src, mut rx) = (0, 0);
    for (index, line) in input.lines().enumerate() {
        let line = line?;
        let fields: Vec<_> = line
            .split('#')
            .next()
            .unwrap_or("")
            .split_whitespace()
            .collect();
        match fields.as_slice() {
            ["media", kind, flags, a, b, c, d, expected] => {
                let result = diplay_core::media_decision(
                    kind.parse()?,
                    flags.parse()?,
                    a.parse()?,
                    b.parse()?,
                    c.parse()?,
                    d.parse()?,
                );
                if result < 0 || result != expected.parse::<i64>()? {
                    return Err(format!(
                        "media mismatch at line {}: expected {expected}, got {result}",
                        index + 1
                    )
                    .into());
                }
                println!("media kind={kind} result={result}");
            }
            ["session", state, event, generation, token, flags, expected] => {
                let result = session_step(
                    state.parse()?,
                    event.parse()?,
                    generation.parse()?,
                    token.parse()?,
                    flags.parse()?,
                );
                if result < 0 || result != expected.parse::<i64>()? {
                    return Err(format!(
                        "session mismatch at line {}: expected {expected}, got {result}",
                        index + 1
                    )
                    .into());
                }
                println!("session event={event} result={result}");
            }
            ["recovery", kind, flags, now, a, b, c, d, expected] => {
                let result = recovery(
                    kind.parse()?,
                    flags.parse()?,
                    now.parse()?,
                    a.parse()?,
                    b.parse()?,
                    c.parse()?,
                    d.parse()?,
                );
                if result < 0 || result != expected.parse::<i64>()? {
                    return Err(format!(
                        "recovery mismatch at line {}: expected {expected}, got {result}",
                        index + 1
                    )
                    .into());
                }
                println!("recovery kind={kind} result={result}");
            }
            ["read", seq, wait] => {
                let wait: u64 = wait.parse()?;
                let seq = if *seq == "-" {
                    None
                } else {
                    Some(seq.parse()?)
                };
                let sample = receive(expected, seq, wait.try_into()?);
                expected = sample.next;
                println!("{sample:?}");
            }
            ["frame", next_src, next_rx] => {
                let (a, b) = (next_src.parse()?, next_rx.parse()?);
                println!("excess_ns={}", frame_excess(src, a, rx, b));
                (src, rx) = (a, b);
            }
            [] => (),
            _ => return Err(format!("invalid metadata on line {}", index + 1).into()),
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    #[test]
    fn media_and_link_metadata_match() {
        replay(&include_bytes!("../../media-cases.txt")[..]).unwrap();
        assert!(replay(&b"media 62 0 1 2 0 0 1"[..]).is_err());
    }

    use super::*;

    #[test]
    fn session_snapshots_replay_individually_and_reject_bad_records() {
        let fixtures = include_bytes!("../../session-cases.txt");
        replay(&fixtures[..]).unwrap();
        let err = replay(&b"# header\nsession 0 1 0 0 0 16"[..]).unwrap_err();
        assert!(err.to_string().contains("session mismatch at line 2"));
        assert!(replay(&b"session 0 99 0 0 0 -1"[..]).is_err());
        assert!(replay(&b"session 1 6 0 2147483648 0 0"[..]).is_err());
    }

    #[test]
    fn fixed_policy_snapshots_match_and_corrupt_expectations_fail() {
        let fixtures = include_bytes!("../../recovery-cases.txt");
        replay(&fixtures[..]).unwrap();
        assert!(replay(&b"recovery 41 0 0 0 0 0 0 4000"[..]).is_err());
        assert!(replay(&b"recovery 99 0 0 0 0 0 0 -1"[..]).is_err());
    }
}

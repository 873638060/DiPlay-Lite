//! Replay a single synthetic stream, one metadata event per line.
use diplay_core::{frame_excess, receive};
use std::io::{self, BufRead};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut expected = None;
    let (mut src, mut rx) = (0, 0);
    for (index, line) in io::stdin().lock().lines().enumerate() {
        let line = line?;
        let fields: Vec<_> = line.split_whitespace().collect();
        match fields.as_slice() {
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

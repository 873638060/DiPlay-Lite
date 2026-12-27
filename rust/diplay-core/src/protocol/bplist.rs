//! Bounded, offline bplist00 reader for synthetic control-message fixtures.
//! Values borrow data and ASCII strings. No encoding, transport or platform integration.
#![forbid(unsafe_code)]

use std::borrow::Cow;
use std::collections::BTreeSet;

const BYTE_LIMIT: usize = 1024 * 1024;
const OBJECT_LIMIT: usize = 4096;
const REFERENCE_LIMIT: usize = 8192;
const DEPTH_LIMIT: usize = 32;

#[derive(Debug, PartialEq)]
pub enum Value<'a> {
    Null,
    Bool(bool),
    Integer(i64),
    Float(f32),
    Double(f64),
    /// Seconds relative to 2001-01-01 UTC, without conversion to java.util.Date.
    DateSeconds(f64),
    Data(&'a [u8]),
    Text(Cow<'a, str>),
    Array(Vec<Value<'a>>),
    Dictionary(Vec<(Cow<'a, str>, Value<'a>)>),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Error {
    Header,
    Offset,
    Length,
    Reference,
    Cycle,
    Unsupported,
    Text,
    Key,
    Limit,
}

fn take<'a>(src: &mut &'a [u8], length: usize) -> Result<&'a [u8], Error> {
    let (part, rest) = src.split_at_checked(length).ok_or(Error::Length)?;
    *src = rest;
    Ok(part)
}

fn unsigned(src: &mut &[u8], width: usize) -> Result<u64, Error> {
    if !(1..=8).contains(&width) {
        return Err(Error::Unsupported);
    }
    Ok(take(src, width)?
        .iter()
        .fold(0, |v, &b| (v << 8) | u64::from(b)))
}

fn number(src: &mut &[u8], width: usize) -> Result<usize, Error> {
    usize::try_from(unsigned(src, width)?).map_err(|_| Error::Length)
}

fn length(src: &mut &[u8], tag: u8) -> Result<usize, Error> {
    if tag & 15 != 15 {
        return Ok(usize::from(tag & 15));
    }
    let marker = take(src, 1)?[0];
    if !(0x10..=0x13).contains(&marker) {
        return Err(Error::Unsupported);
    }
    number(src, 1 << (marker & 15))
}

/// Read one complete binary plist. Physical objects follow the encoder's table order.
/// The expansion budgets also apply to repeated references to shared objects.
pub fn decode(bytes: &[u8]) -> Result<Value<'_>, Error> {
    if bytes.len() > BYTE_LIMIT {
        return Err(Error::Limit);
    }
    if bytes.len() < 40 || !bytes.starts_with(b"bplist00") {
        return Err(Error::Header);
    }
    let (body, trailer) = bytes.split_at(bytes.len() - 32);
    let offset_width = usize::from(trailer[6]);
    let ref_width = usize::from(trailer[7]);
    if !(1..=8).contains(&offset_width) || !(1..=8).contains(&ref_width) {
        return Err(Error::Header);
    }
    let mut fields = &trailer[8..];
    let count = number(&mut fields, 8)?;
    let root = number(&mut fields, 8)?;
    let table = number(&mut fields, 8)?;
    if count > OBJECT_LIMIT {
        return Err(Error::Limit);
    }
    if root >= count {
        return Err(Error::Reference);
    }
    if table <= 8 || body.len().checked_sub(table) != Some(count * offset_width) {
        return Err(Error::Offset);
    }
    let mut offsets = &body[table..];
    let mut start = number(&mut offsets, offset_width)?;
    if start != 8 {
        return Err(Error::Offset);
    }
    let mut objects = Vec::with_capacity(count);
    for index in 0..count {
        let end = if index + 1 == count {
            table
        } else {
            number(&mut offsets, offset_width)?
        };
        if end <= start || end > table {
            return Err(Error::Offset);
        }
        objects.push(&body[start..end]);
        start = end;
    }
    Reader {
        objects,
        active: vec![false; count],
        ref_width,
        refs_left: REFERENCE_LIMIT,
        bytes_left: BYTE_LIMIT,
    }
    .read(root, 0)
}

struct Reader<'a> {
    objects: Vec<&'a [u8]>,
    active: Vec<bool>,
    ref_width: usize,
    refs_left: usize,
    bytes_left: usize,
}

impl<'a> Reader<'a> {
    fn read(&mut self, index: usize, depth: usize) -> Result<Value<'a>, Error> {
        let mut src = *self.objects.get(index).ok_or(Error::Reference)?;
        if depth > DEPTH_LIMIT {
            return Err(Error::Limit);
        }
        if self.active[index] {
            return Err(Error::Cycle);
        }
        // Errors terminate the entire parse. Clear the path mark after successful expansion.
        self.active[index] = true;
        let tag = take(&mut src, 1)?[0];
        let value = match tag {
            0x00 => Value::Null,
            0x08 | 0x09 => Value::Bool(tag == 0x09),
            // Preserve Kotlin Long bit patterns, including unsigned 64-bit inputs.
            0x10..=0x13 => Value::Integer(unsigned(&mut src, 1 << (tag & 15))? as i64),
            0x80..=0x87 => Value::Integer(unsigned(&mut src, usize::from(tag & 15) + 1)? as i64),
            0x22 => Value::Float(f32::from_bits(unsigned(&mut src, 4)? as u32)),
            0x23 => Value::Double(f64::from_bits(unsigned(&mut src, 8)?)),
            0x33 => Value::DateSeconds(f64::from_bits(unsigned(&mut src, 8)?)),
            0x40..=0x6f => {
                let n = length(&mut src, tag)?;
                let size = if tag >= 0x60 {
                    n.checked_mul(2).ok_or(Error::Length)?
                } else {
                    n
                };
                let data = take(&mut src, size)?;
                self.bytes_left = self.bytes_left.checked_sub(size).ok_or(Error::Limit)?;
                match tag >> 4 {
                    4 => Value::Data(data),
                    5 if data.is_ascii() => Value::Text(Cow::Borrowed(
                        std::str::from_utf8(data).map_err(|_| Error::Text)?,
                    )),
                    5 => return Err(Error::Text),
                    _ => {
                        let units = data
                            .as_chunks::<2>()
                            .0
                            .iter()
                            .copied()
                            .map(u16::from_be_bytes);
                        let text = char::decode_utf16(units)
                            .collect::<Result<String, _>>()
                            .map_err(|_| Error::Text)?;
                        Value::Text(Cow::Owned(text))
                    }
                }
            }
            0xa0..=0xaf | 0xc0..=0xdf => {
                let n = length(&mut src, tag)?;
                let dict = tag >> 4 == 0xd;
                let refs = n
                    .checked_mul(if dict { 2 } else { 1 })
                    .ok_or(Error::Length)?;
                // Debit both keys and values before reserving memory for this container.
                self.refs_left = self.refs_left.checked_sub(refs).ok_or(Error::Limit)?;
                let data = take(&mut src, refs * self.ref_width)?;
                if dict {
                    let (mut keys, mut values) = data.split_at(n * self.ref_width);
                    let mut pairs = Vec::with_capacity(n);
                    for _ in 0..n {
                        let key_index = number(&mut keys, self.ref_width)?;
                        let Value::Text(key) = self.read(key_index, depth + 1)? else {
                            return Err(Error::Key);
                        };
                        let value_index = number(&mut values, self.ref_width)?;
                        pairs.push((key, self.read(value_index, depth + 1)?));
                    }
                    let mut seen = BTreeSet::new();
                    if pairs.iter().any(|(key, _)| !seen.insert(key.as_ref())) {
                        return Err(Error::Key);
                    }
                    Value::Dictionary(pairs)
                } else {
                    let mut list = Vec::with_capacity(n);
                    let mut refs = data;
                    for _ in 0..n {
                        let child = number(&mut refs, self.ref_width)?;
                        list.push(self.read(child, depth + 1)?);
                    }
                    Value::Array(list)
                }
            }
            _ => return Err(Error::Unsupported),
        };
        if !src.is_empty() {
            return Err(Error::Length);
        }
        self.active[index] = false;
        Ok(value)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    // BplistCodec.encode(linkedMapOf("mode" to "导航", "on" to true, "items" to listOf(256, false)))
    const KOTLIN: &[u8] = &[
        98, 112, 108, 105, 115, 116, 48, 48, 211, 1, 2, 3, 4, 5, 6, 84, 109, 111, 100, 101, 82,
        111, 110, 85, 105, 116, 101, 109, 115, 98, 91, 252, 130, 42, 9, 162, 7, 8, 17, 1, 0, 8, 8,
        15, 20, 23, 29, 34, 35, 38, 41, 0, 0, 0, 0, 0, 0, 1, 1, 0, 0, 0, 0, 0, 0, 0, 9, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 42,
    ];

    fn fixture(parts: &[&[u8]]) -> Vec<u8> {
        let mut bytes = b"bplist00".to_vec();
        let mut offsets = Vec::new();
        for part in parts {
            offsets.extend_from_slice(&(bytes.len() as u32).to_be_bytes());
            bytes.extend_from_slice(part);
        }
        let table = bytes.len() as u64;
        bytes.extend(offsets);
        bytes.extend([0, 0, 0, 0, 0, 0, 4, 1]);
        bytes.extend((parts.len() as u64).to_be_bytes());
        bytes.extend(0u64.to_be_bytes());
        bytes.extend(table.to_be_bytes());
        bytes
    }

    #[test]
    fn kotlin_dictionary_retains_order_nested_values_and_utf16() {
        assert_eq!(
            decode(KOTLIN),
            Ok(Value::Dictionary(vec![
                ("mode".into(), Value::Text("导航".into())),
                ("on".into(), Value::Bool(true)),
                (
                    "items".into(),
                    Value::Array(vec![Value::Integer(256), Value::Bool(false)])
                )
            ]))
        );
    }

    #[test]
    fn primitive_types_and_reused_references() {
        let b = fixture(&[
            &[0xc6, 1, 2, 3, 4, 5, 4],
            &[0],
            &[0x22, 0x3f, 0x80, 0, 0],
            &[0x81, 1, 2],
            &[0x42, 0, 255],
            &[0x33, 0, 0, 0, 0, 0, 0, 0, 0],
        ]);
        assert_eq!(
            decode(&b),
            Ok(Value::Array(vec![
                Value::Null,
                Value::Float(1.0),
                Value::Integer(258),
                Value::Data(&[0, 255]),
                Value::DateSeconds(0.0),
                Value::Data(&[0, 255])
            ]))
        );
    }

    #[test]
    fn incomplete_or_misplaced_tables_are_rejected() {
        for n in 0..KOTLIN.len() {
            assert!(decode(&KOTLIN[..n]).is_err());
        }
        for (i, value) in [
            (0, 0),
            (42, 7),
            (43, 8),
            (44, 42),
            (KOTLIN.len() - 26, 0),
            (KOTLIN.len() - 25, 9),
            (KOTLIN.len() - 9, 9),
            (KOTLIN.len() - 1, 43),
        ] {
            let mut b = KOTLIN.to_vec();
            b[i] = value;
            assert!(decode(&b).is_err());
        }
        assert_eq!(decode(&fixture(&[&[0xa1, 1]])), Err(Error::Reference));
    }

    #[test]
    fn object_boundaries_do_not_bleed_into_adjacent_objects() {
        for tag in [
            &[0x42, 1][..],
            &[0x6f, 0x10, 1, 0],
            &[0x10],
            &[0x23, 0],
            &[0x09, 0],
            &[0x4f, 0x10],
            &[0xaf, 0x13, 255, 255, 255, 255, 255, 255, 255, 255],
        ] {
            assert!(decode(&fixture(&[tag, &[0]])).is_err());
        }
        assert_eq!(
            decode(&fixture(&[&[0x4f, 0x01, 0]])),
            Err(Error::Unsupported)
        );
        assert_eq!(decode(&fixture(&[&[0x14]])), Err(Error::Unsupported));
    }

    #[test]
    fn text_and_dictionary_keys_are_strict() {
        assert_eq!(decode(&fixture(&[&[0x51, 128]])), Err(Error::Text));
        assert_eq!(decode(&fixture(&[&[0x61, 0xd8, 0]])), Err(Error::Text));
        assert_eq!(decode(&fixture(&[&[0xd1, 1, 1], &[0x09]])), Err(Error::Key));
        assert_eq!(
            decode(&fixture(&[&[0xd2, 1, 1, 2, 2], &[0x51, 97], &[0x08]])),
            Err(Error::Key)
        );
    }

    #[test]
    fn path_cycles_and_excessive_depth_are_distinct() {
        assert_eq!(
            decode(&fixture(&[&[0xa1, 1], &[0xa1, 0]])),
            Err(Error::Cycle)
        );
        for levels in [DEPTH_LIMIT, DEPTH_LIMIT + 1] {
            let parts: Vec<_> = (1..=levels).map(|i| [0xa1, i as u8]).collect();
            let mut refs: Vec<&[u8]> = parts.iter().map(|p| p.as_slice()).collect();
            refs.push(&[0]);
            assert_eq!(decode(&fixture(&refs)).is_ok(), levels == DEPTH_LIMIT);
        }
    }

    #[test]
    fn repeated_subtrees_share_a_single_expansion_budget() {
        let nodes: Vec<_> = (1..=4)
            .map(|i| {
                let mut children = [i; 15];
                children[0] = 0xae;
                children
            })
            .collect();
        let mut refs: Vec<&[u8]> = nodes.iter().map(|p| p.as_slice()).collect();
        refs.push(&[0x09]);
        assert_eq!(decode(&fixture(&refs)), Err(Error::Limit));
        let mut blob = vec![0x4f, 0x12, 0, 4, 0, 0];
        blob.resize(6 + 262_144, 0);
        assert_eq!(
            decode(&fixture(&[&[0xa5, 1, 1, 1, 1, 1], &blob])),
            Err(Error::Limit)
        );
    }

    #[test]
    fn declared_and_physical_limits_are_checked_before_allocation() {
        assert_eq!(decode(&vec![0; BYTE_LIMIT + 1]), Err(Error::Limit));
        let mut b = KOTLIN.to_vec();
        let i = b.len() - 24;
        b[i..i + 8].copy_from_slice(&((OBJECT_LIMIT + 1) as u64).to_be_bytes());
        assert_eq!(decode(&b), Err(Error::Limit));
    }
}

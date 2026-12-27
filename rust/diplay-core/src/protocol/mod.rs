//! Offline transport models. Inputs are synthetic cleartext fixtures only.
//! No sockets, credentials, authentication, payload forwarding or native handles.
#![forbid(unsafe_code)]

pub mod bplist;
pub mod iap2;
pub mod rtsp;
mod wire;

#[cfg(test)]
mod replay;

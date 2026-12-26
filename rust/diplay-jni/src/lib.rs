//! Primitive-only JNI calls. No VM pointers are dereferenced, stored or shared.
#![forbid(unsafe_op_in_unsafe_fn)]
use std::ffi::c_void;

#[no_mangle]
pub extern "system" fn Java_com_shilapi_xcertplay_media_PolicyBindings_decide(
    _: *mut c_void,
    _: *mut c_void,
    kind: i32,
    flags: i32,
    a: i64,
    b: i64,
    c: i64,
    d: i64,
) -> i64 {
    core_logic::media_decision(kind, flags, a, b, c, d)
}

#[no_mangle]
pub extern "system" fn Java_com_shilapi_xcertplay_orchestration_SessionBindings_step(
    _: *mut c_void,
    _: *mut c_void,
    state: i64,
    event: i32,
    generation: i32,
    token: i32,
    flags: i32,
) -> i64 {
    core_logic::session_step(state, event, generation, token, flags)
}

#[no_mangle]
pub extern "system" fn Java_com_shilapi_xcertplay_orchestration_RecoveryBindings_decide(
    _: *mut c_void,
    _: *mut c_void,
    kind: i32,
    flags: i32,
    now: i64,
    a: i64,
    b: i64,
    c: i64,
    d: i64,
) -> i64 {
    core_logic::recovery(kind, flags, now, a, b, c, d)
}

#[no_mangle]
pub extern "system" fn Java_com_shilapi_xcertplay_airplay_RustBindings_abiVersion(
    _: *mut c_void,
    _: *mut c_void,
) -> i32 {
    1
}

// Bits 0..16: next expected sequence + 1 (zero = absent).
// Bits 17..31: forward gap. Bits 32 and 33: late and long read.
#[no_mangle]
pub extern "system" fn Java_com_shilapi_xcertplay_airplay_RustBindings_observeRead(
    _: *mut c_void,
    _: *mut c_void,
    expected: i32,
    seq: i32,
    read_ns: i64,
) -> i64 {
    if !(-1..=65535).contains(&expected) || !(-1..=65535).contains(&seq) || read_ns < 0 {
        return -1;
    }
    let r = core_logic::receive(
        u16::try_from(expected).ok(),
        u16::try_from(seq).ok(),
        read_ns,
    );
    r.next.map_or(0, |n| i64::from(n) + 1)
        | (i64::from(r.missing) << 17)
        | (i64::from(r.late) << 32)
        | (i64::from(r.long_read) << 33)
}

#[no_mangle]
pub extern "system" fn Java_com_shilapi_xcertplay_airplay_RustBindings_frameExcess(
    _: *mut c_void,
    _: *mut c_void,
    prev_src: i64,
    src: i64,
    prev_rx: i64,
    rx: i64,
) -> i64 {
    core_logic::frame_excess(prev_src, src, prev_rx, rx)
}

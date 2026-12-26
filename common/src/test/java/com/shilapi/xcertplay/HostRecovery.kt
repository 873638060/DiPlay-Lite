package com.shilapi.xcertplay

import com.shilapi.xcertplay.orchestration.RecoveryShadow
import com.shilapi.xcertplay.shared.BuildConfig
import org.junit.Assume.assumeTrue

internal fun hostRecovery(domain: String): RecoveryShadow {
    val path = System.getProperty("diplay.rustTestLibrary")
    assumeTrue("Requires -PdiplayRustShadow=true and a host JNI library", BuildConfig.RUST_SHADOW && path != null)
    System.load(checkNotNull(path))
    return checkNotNull(RecoveryShadow.create(domain, {}, loadLibrary = {}))
}

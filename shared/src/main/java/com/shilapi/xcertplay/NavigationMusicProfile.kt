package com.shilapi.xcertplay

/** Activated by the MT3561 application's Application before any component starts.
 * Library consumers retain their original behavior. Persisted optional switches cannot
 * override this product profile, including after an in-place upgrade.
 */
object NavigationMusicProfile {
    @Volatile var enabled: Boolean = false
}

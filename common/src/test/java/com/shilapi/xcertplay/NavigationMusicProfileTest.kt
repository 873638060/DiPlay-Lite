package com.shilapi.xcertplay

import com.shilapi.xcertplay.hud.BydOutputSettings
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 33], manifest = Config.NONE)
class NavigationMusicProfileTest {
    @After fun resetProfile() { NavigationMusicProfile.enabled = false }

    @Test fun upgradeCannotReenableRemovedFeaturesButKeepsMusicBuffer() {
        val context = RuntimeEnvironment.getApplication()
        NavigationMusicProfile.enabled = false
        AirPlayPersistence.saveClusterMapEnabled(context, true)
        AirPlayPersistence.saveAdbClusterEnabled(context, true)
        // The preference is the 500 ms startup threshold; playback allocates 700 ms capacity.
        AirPlayPersistence.saveMediaBufferMillis(context, 500)
        BydOutputSettings.setEnabled(context, true)
        BydOutputSettings.setBatteryToIphone(context, true)
        BydOutputSettings.setWheelSpeedToIphone(context, true)
        BydOutputSettings.setVideoWhileParked(context, true)
        BydOutputSettings.setCarPlayCalls(context, true)
        NavigationMusicProfile.enabled = true
        assertFalse(AirPlayPersistence.loadClusterMapEnabled(context))
        assertFalse(AirPlayPersistence.loadAdbClusterEnabled(context))
        assertFalse(BydOutputSettings.enabled(context))
        assertFalse(BydOutputSettings.available(context))
        assertFalse(BydOutputSettings.batteryToIphoneActive(context))
        assertFalse(BydOutputSettings.wheelSpeedToIphoneActive(context))
        assertFalse(BydOutputSettings.videoWhileParkedActive(context))
        assertFalse(BydOutputSettings.carPlayCalls(context))
        assertEquals(500, AirPlayPersistence.loadMediaBufferMillis(context))
    }
}

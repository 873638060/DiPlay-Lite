package com.shilapi.xcertplay

import android.content.BroadcastReceiver
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.view.Surface
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.orchestration.SessionShadow
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.verify
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.util.concurrent.PausedExecutorService
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
@LooperMode(LooperMode.Mode.PAUSED)
class CarPlayWifiRecoveryTest {
    private lateinit var activity: CarPlayHostActivity
    private lateinit var controllers: MockedConstruction<CarPlayController>
    private lateinit var teardown: PausedExecutorService
    private val previousProfile = NavigationMusicProfile.enabled

    @Before fun setup() {
        CarPlayBackgroundSession.clear()
        NavigationMusicProfile.enabled = true
        activity = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        controllers = mockConstruction(CarPlayController::class.java)
        field<ExecutorService>("teardownExecutor").shutdownNow()
        teardown = PausedExecutorService()
        set("teardownExecutor", teardown)
        val size = Class.forName("com.shilapi.xcertplay.CarPlayHostActivity\$DisplaySize")
            .getDeclaredConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(1024, 600)
        set("activeDisplaySize", size)
        set("airPlayIdentity", AirPlayIdentity.generate())
        set("mfiTarget", MfiTarget.USB_CH341)
        set("wirelessEnabled", true)
        set("wirelessPermissionsReady", true)
        set("microphonePermissionResolved", true)
        set("directSurfaceView", AirPlayPersistence.loadDirectSurfaceView(activity))
    }

    @After fun cleanup() {
        field<AtomicBoolean>("shuttingDown").set(true)
        field<Handler>("mainHandler").removeCallbacksAndMessages(null)
        CarPlayMediaKeys.detach(field<CarPlayController?>("controller"))
        field<AndroidMediaSink?>("sink")?.close()
        field<ExecutorService>("airPlayCommandExecutor").shutdownNow()
        teardown.shutdownNow()
        controllers.close()
        CarPlayBackgroundSession.clear()
        NavigationMusicProfile.enabled = previousProfile
    }

    @Test fun disabledP2pRetiresOnlyTheCurrentSessionAndResumesExactlyOnce() {
        startActiveSession()
        val original = controllers.constructed().single()
        broadcast(false)
        broadcast(false)
        assertEquals(1, field<Int>("restartGeneration"))
        finishTeardown()
        verify(original).close()
        assertNull(field<AirPlaySession?>("activeAirPlaySession"))
        assertEquals(1, field<Int?>("waitingForWifiGeneration"))
        assertEquals(activity.getString(R.string.turn_on_wi_fi_in_the_head_unit_s_settings_to_connect),
            field<String>("latestStage"))
        broadcast(false)
        assertEquals(1, field<Int>("restartGeneration"))
        assertEquals(1, controllers.constructed().size)
        broadcast(true)
        broadcast(true)
        assertNull(field<Int?>("waitingForWifiGeneration"))
        assertEquals(2, controllers.constructed().size)
        verify(controllers.constructed().last()).start()
    }

    @Test fun stoppingWhileWaitingForWifiCannotReopenCarPlay() {
        startActiveSession()
        broadcast(false)
        finishTeardown()
        CarPlayBackgroundSession.stop()
        broadcast(true)
        assertTrue(field<AtomicBoolean>("shuttingDown").get())
        assertNull(field<Int?>("waitingForWifiGeneration"))
        assertEquals(1, controllers.constructed().size)
        finishTeardown()
    }

    @Test fun wifiRestoredDuringTeardownStartsOnlyOnceDespiteOldSessionEnding() {
        startActiveSession()
        val oldSession = field<AirPlaySession>("activeAirPlaySession")
        val oldListener = listener()
        broadcast(false)
        broadcast(true)
        oldListener.onSessionEnded(oldSession)
        assertEquals(1, controllers.constructed().size)
        finishTeardown()
        broadcast(true)
        assertEquals(1, field<Int>("restartGeneration"))
        assertNull(field<Int?>("waitingForWifiGeneration"))
        assertFalse(field<Boolean>("reconnectScheduled"))
        assertEquals(2, controllers.constructed().size)
        verify(controllers.constructed().last()).start()
    }

    @Test fun stopDuringTeardownRejectsDelayedLossAndRestoredWifi() {
        startActiveSession()
        listener().onTransportError("link lost")
        val oldRetry = field<Runnable>("pendingLossRetry")
        broadcast(false)
        CarPlayBackgroundSession.stop()
        broadcast(true)
        oldRetry.run()
        finishTeardown()
        assertFalse(CarPlayBackgroundSession.hasSession())
        assertFalse(field<Boolean>("reconnectScheduled"))
        assertEquals(1, controllers.constructed().size)
    }

    @Test fun stopBeforeFirstControllerInvalidatesTheOwnerlessWifiWait() {
        broadcast(false)
        start()
        assertFalse(CarPlayBackgroundSession.hasSession())
        assertEquals(0, field<Int?>("waitingForWifiGeneration"))
        CarPlayBackgroundSession.stop()
        broadcast(true)
        start() // A permission or display-ready callback still held by the original host.
        assertTrue(controllers.constructed().isEmpty())
    }

    @Test fun stopInvalidatesTheQueuedAdoptionCheckInTheKeepOwnerWindow() {
        val previous = mock(CarPlayController::class.java)
        CarPlayBackgroundSession.store(previous, mock(AndroidMediaSink::class.java), 1024, 600, Any(),
            CarPlaySessionDisplay(1024, 600, Surface.ROTATION_0, false, false, 1024, 600)) { done ->
            CarPlayBackgroundSession.clear()
            done()
        }
        CarPlayBackgroundSession.clear(previous, keepOwner = true)
        assertTrue(CarPlayBackgroundSession.hasSession())
        assertNull(CarPlayBackgroundSession.snapshot())
        broadcast(true)
        start()
        shadowOf(Looper.getMainLooper()).idleFor(499, TimeUnit.MILLISECONDS)
        assertTrue(controllers.constructed().isEmpty())
        CarPlayBackgroundSession.stop()
        assertFalse(CarPlayBackgroundSession.hasSession())
        shadowOf(Looper.getMainLooper()).idleFor(501, TimeUnit.MILLISECONDS)
        assertTrue(controllers.constructed().isEmpty())
    }

    @Test fun staleOwnerCannotChangeTheReplacementHostsSessionStatus() {
        startActiveSession()
        val original = field<AirPlaySession>("activeAirPlaySession")
        val oldListener = listener()
        ReflectionHelpers.setField(CarPlayBackgroundSession, "owner", Any())
        CarPlayBackgroundSession.active = false
        oldListener.onSessionActive(mock(AirPlaySession::class.java))
        assertFalse(CarPlayBackgroundSession.active)
        assertSame(original, field<AirPlaySession>("activeAirPlaySession"))
        CarPlayBackgroundSession.active = true
        oldListener.onSessionEnded(original)
        assertTrue(CarPlayBackgroundSession.active)
        assertFalse(field<Boolean>("reconnectScheduled"))
    }

    @Test fun sameSessionBecomingActiveClearsBothKindsOfDeferredLoss() {
        startActiveSession()
        val session = field<AirPlaySession>("activeAirPlaySession")
        val listener = listener()
        listener.onTransportError("transient tunnel error")
        val oldRetry = field<Runnable>("pendingLossRetry")
        listener.onSessionActive(session)
        assertNull(field<Runnable?>("pendingLossRetry"))
        assertFalse(field<Boolean>("reconnectScheduled"))
        oldRetry.run()
        assertEquals(0, field<Int>("restartGeneration"))

        // The loss can be reported before Android delivers the Wi-Fi broadcast.
        setWifiEnabled(false)
        listener.onTransportError("Wi-Fi off")
        assertEquals(0, field<Int?>("waitingForWifiGeneration"))
        setWifiEnabled(true)
        listener.onSessionActive(session)
        assertNull(field<Int?>("waitingForWifiGeneration"))
        broadcast(true)
        assertFalse(field<Boolean>("reconnectScheduled"))
        assertEquals(1, controllers.constructed().size)
    }

    @Test fun restoredSessionInvalidatesOldRetryEvenWhenItsControllerHasNotChanged() {
        startActiveSession()
        val listener = listener()
        listener.onTransportError("first loss")
        val oldCallback = field<Runnable>("pendingLossRetry")
        assertTrue(field<Boolean>("reconnectScheduled"))
        listener.onSessionActive(mock(AirPlaySession::class.java))
        assertFalse(field<Boolean>("reconnectScheduled"))
        assertNull(field<Runnable?>("pendingLossRetry"))
        listener.onTransportError("second loss")
        val nextCallback = field<Runnable>("pendingLossRetry")
        assertNotSame(oldCallback, nextCallback)
        oldCallback.run()
        assertTrue(field<Boolean>("reconnectScheduled"))
        assertSame(nextCallback, field<Runnable>("pendingLossRetry"))
        assertEquals(0, field<Int>("restartGeneration"))
        listener.onSessionActive(mock(AirPlaySession::class.java))
        shadowOf(Looper.getMainLooper()).idleFor(2_500L, TimeUnit.MILLISECONDS)
        assertEquals(0, field<Int>("restartGeneration"))
        assertEquals(1, controllers.constructed().size)
    }

    @Test fun staleOwnerOtherTransportAndExhaustedBudgetDoNotRestart() {
        startActiveSession()
        ReflectionHelpers.setField(CarPlayBackgroundSession, "owner", Any())
        broadcast(false)
        assertEquals(0, field<Int>("restartGeneration"))
        ReflectionHelpers.setField(CarPlayBackgroundSession, "owner", activity)
        set("wirelessHotspotMode", WirelessHotspotMode.MANUAL)
        broadcast(false)
        assertEquals(0, field<Int>("restartGeneration"))
        set("wirelessHotspotMode", WirelessHotspotMode.WIFI_P2P)
        set("startupRetryStopped", true)
        broadcast(false)
        assertEquals(0, field<Int>("restartGeneration"))
    }

    @Test fun initialWaitHasNoOwnerAndAnOldGenerationCannotConsumeIt() {
        broadcast(false)
        start()
        assertEquals(0, field<Int?>("waitingForWifiGeneration"))
        set("waitingForWifiGeneration", -1)
        broadcast(true)
        assertTrue(controllers.constructed().isEmpty())
        set("waitingForWifiGeneration", 0)
        broadcast(true)
        broadcast(true)
        assertEquals(1, controllers.constructed().size)
    }

    @Test fun hostJniFollowsActivityThroughWaitRestoreLateRetryTeardownAndStop() {
        val path = System.getProperty("diplay.rustTestLibrary")
        org.junit.Assume.assumeTrue(com.shilapi.xcertplay.shared.BuildConfig.RUST_SHADOW && path != null)
        // Robolectric uses an isolated classloader. Its copy must not claim the plain JVM tests' DLL.
        val library = java.io.File(checkNotNull(path))
        val copy = java.io.File.createTempFile("diplay-session-", "." + library.extension)
        copy.deleteOnExit()
        library.inputStream().use { input -> copy.outputStream().use { input.copyTo(it) } }
        val lines = mutableListOf<String>()
        val observer = checkNotNull(SessionShadow.create(lines::add) { System.load(copy.absolutePath) })
        set("sessionShadow", observer)
        broadcast(false)
        start()
        broadcast(true)
        val first = listener()
        val phone = mock(AirPlaySession::class.java)
        first.onSessionActive(phone)
        first.onTransportError("temporary")
        val stale = field<Runnable>("pendingLossRetry")
        first.onSessionActive(phone)
        stale.run()
        first.onSessionEnded(phone)
        val current = field<Runnable>("pendingLossRetry")
        current.run()
        first.onSessionActive(phone)
        finishTeardown()
        assertEquals(2, controllers.constructed().size)
        val second = listener()
        second.onSessionActive(mock(AirPlaySession::class.java))
        CarPlayBackgroundSession.stop()
        second.onSessionEnded(phone)
        finishTeardown()
        assertTrue(lines.toString(), observer.checked >= 15)
        assertEquals(lines.toString(), 0L, observer.differences)
        assertTrue(lines.all { "rustSession=v1" in it })
        val events = lines.map { it.substringAfter("replay=[session ").split(' ')[1].toInt() }
        assertEquals((1..11).toSet(), events.toSet())
    }

    private fun startActiveSession() {
        broadcast(true)
        start()
        assertTrue(CarPlayBackgroundSession.isOwner(activity))
        set("activeAirPlaySession", mock(AirPlaySession::class.java))
    }

    private fun start() = ReflectionHelpers.callInstanceMethod<Unit>(activity, "maybeStartCarPlay")

    private fun listener() = ReflectionHelpers.callInstanceMethod<AirPlaySessionListener>(
        activity, "createSessionListener",
        ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, field<Int>("restartGeneration")),
    )

    private fun finishTeardown() {
        teardown.runAll()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Suppress("DEPRECATION")
    private fun setWifiEnabled(enabled: Boolean) {
        activity.applicationContext.getSystemService(WifiManager::class.java).isWifiEnabled = enabled
    }

    private fun broadcast(enabled: Boolean) {
        setWifiEnabled(enabled)
        field<BroadcastReceiver>("wifiStateReceiver").onReceive(activity, Intent(WifiManager.WIFI_STATE_CHANGED_ACTION))
    }

    private fun set(name: String, value: Any) = ReflectionHelpers.setField(activity, name, value)
    private fun <T> field(name: String): T = ReflectionHelpers.getField(activity, name)
}

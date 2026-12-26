package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.airplay.*
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class WirelessTcpOwnershipTest {
    @Test fun staleCloseCannotRearmOrRestoreBluetoothForReplacement() {
        val config = AirPlayConfig("test", "test", "", "1", AirPlayDisplayConfig(800, 480))
        val identity = AirPlayIdentity(ByteArray(32), ByteArray(32), "test")
        val media = object : AirPlayMediaHandler {}
        val ended = mutableListOf<AirPlaySession>()
        val controller = CarPlayController(
            RuntimeEnvironment.getApplication(),
            CarPlayRuntimeConfig(
                mfiTarget = MfiTarget.LOCAL,
                transport = CarPlayTransport.WIRELESS,
                identification = Iap2IdentificationConfig("test", "test", "test", "test", "1", "1", 3),
            ),
            config, identity, PairingStore(),
            object : AirPlaySessionListener {
                override fun onSessionEnded(session: AirPlaySession) { ended.add(session) }
            },
            media, {},
        )
        val owner = AirPlayListenerIdentity(0)
        val scheduled = mutableListOf<Long>()
        val watch = FirstTcpWatchdog(owner, { delay, _ -> scheduled.add(delay); {} }, {})
        try {
            val phase = controller.javaClass.getDeclaredField("phase").apply { isAccessible = true }
            phase.set(controller, checkNotNull(phase.type.enumConstants).first { it.toString() == "WIRELESS" })
            val listener = controller.javaClass.getDeclaredMethod(
                "wirelessSessionListener", Int::class.javaPrimitiveType, FirstTcpWatchdog::class.java,
            ).apply { isAccessible = true }.invoke(controller, 0, watch) as AirPlaySessionListener
            fun accept(): AirPlaySession {
                val event = AirPlayTcpAccepted(owner, false, 100L)
                assertTrue(watch.accepted(event))
                return AirPlaySession(Socket(), config, identity, PairingStore(), null, listener, media, event)
            }
            val first = accept()
            val second = accept()
            first.close()
            assertTrue(scheduled.isEmpty())
            second.close()
            assertEquals(listOf(5_000L), scheduled)

            val old = accept()
            val replacement = accept()
            listener.onSessionActive(replacement)
            val disabled = ReflectionHelpers.getField<AtomicBoolean>(controller, "autoBtDisabled")
            disabled.set(true)
            old.close()
            assertTrue(disabled.get())
            assertSame(replacement, ReflectionHelpers.getField<AirPlaySession>(controller, "activeSession"))
            assertTrue(ended.isEmpty())
            replacement.close()
            assertFalse(disabled.get())
            assertEquals(listOf(replacement), ended)
            assertEquals(listOf(5_000L), scheduled)
        } finally {
            controller.close()
            controller.awaitClosed(2_000)
        }
    }
}

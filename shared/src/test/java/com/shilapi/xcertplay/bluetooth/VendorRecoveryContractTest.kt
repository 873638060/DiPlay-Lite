package com.shilapi.xcertplay.bluetooth

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import com.anwsdk.service.IAnwSPPDataCallBack
import com.anwsdk.service.IAnwSocketDataCallBack
import com.hsae.bluetoothsdk.IBluetoothCallback
import com.hsae.bluetoothsdk.IBluetoothManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

/** Synchronous local Binder endpoints. No system or vendor services are contacted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 26], manifest = Config.NONE)
class VendorRecoveryContractTest {
    private class Endpoint(
        val token: String,
        val handle: (Int, Parcel, Parcel) -> Unit,
    ) : Binder() {
        val calls = mutableListOf<Int>()

        override fun queryLocalInterface(descriptor: String): IInterface? = null

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            assertEquals(0, flags)
            calls.add(code)
            data.enforceInterface(token)
            handle(code, data, requireNotNull(reply))
            assertEquals(0, data.dataAvail())
            return true
        }
    }

    private class FakeContext(val next: (Int) -> IBinder?) : ContextWrapper(RuntimeEnvironment.getApplication()) {
        val attempts = mutableListOf<ServiceConnection>()
        val released = mutableListOf<ServiceConnection>()

        override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
            assertEquals(Context.BIND_AUTO_CREATE, flags)
            when (service.action) {
                "com.hsae.bluetoothsdk.IBluetoothManager" -> assertEquals("com.hsae.bluetoothservice", service.`package`)
                "com.anwsdk.service.AnwPhoneLink" -> assertEquals("com.anwsdk.service", service.`package`)
                else -> fail("Unexpected service intent")
            }
            attempts.add(conn)
            val binder = next(attempts.size) ?: return false
            conn.onServiceConnected(null, binder)
            return true
        }

        override fun unbindService(conn: ServiceConnection) {
            assertTrue(attempts.contains(conn))
            assertFalse(released.contains(conn))
            released.add(conn)
        }
    }

    private class Manager(val power: Int) {
        var callback: IBinder? = null
        val binder = Endpoint("com.hsae.bluetoothsdk.IBluetoothManager") { code, data, reply ->
            reply.writeNoException()
            when (code) {
                1 -> {
                    callback = data.readStrongBinder()
                    reply.writeInt(if (callback != null) 1 else 0)
                }
                2 -> {
                    val owner = data.readStrongBinder()
                    val matched = owner != null && owner === callback
                    if (matched) callback = null
                    reply.writeInt(if (matched) 1 else 0)
                }
                3 -> assertNull(callback)
                7 -> reply.writeInt(power)
                else -> fail("Unexpected manager request")
            }
        }
    }

    @Test fun hsaeRejectedBindIsRetriedAndLateConnectionCannotStealTheNewService() {
        val first = Manager(0)
        val second = Manager(1)
        val context = FakeContext { if (it == 1) null else second.binder }
        val adapter = HsaeBluetoothAdapter(context)
        assertFalse(adapter.isEnabled())
        assertTrue(adapter.isEnabled())
        assertEquals(2, context.attempts.size)
        val stale = context.attempts.first()
        assertNotSame(stale, context.attempts.last())
        stale.onServiceConnected(null, first.binder)
        stale.onServiceDisconnected(null)
        assertTrue(adapter.isEnabled())
        assertTrue(first.binder.calls.isEmpty())
        assertEquals(listOf(1, 7, 7), second.binder.calls)
    }

    @Test fun hsaeAutomaticReconnectRegistersTheSameCallbackOnTheReplacementManager() {
        val first = Manager(1)
        val replacement = Manager(0)
        val context = FakeContext { first.binder }
        val adapter = HsaeBluetoothAdapter(context)
        assertTrue(adapter.isEnabled())
        val connection = context.attempts.single()
        connection.onServiceDisconnected(null)
        connection.onServiceConnected(null, replacement.binder)
        assertFalse(adapter.isEnabled())
        assertNotNull(first.callback)
        assertSame(first.callback, replacement.callback)
        assertEquals(listOf(1, 7), first.binder.calls)
        assertEquals(listOf(1, 7), replacement.binder.calls)
        // Exercise unregistration and unbind on the Java proxy independently of adapter lifetime.
        val manager = IBluetoothManager.Stub.asInterface(replacement.binder)
        assertFalse(manager.unregistCallback(null))
        assertTrue(manager.unregistCallback(IBluetoothCallback.Stub.asInterface(first.callback)))
        manager.unBindService()
        assertEquals(listOf(1, 7, 2, 2, 3), replacement.binder.calls)
    }

    @Test fun managerProxyReadsRemoteExceptionsBeforeResultsAndRecoversOnNextCall() {
        var refused = true
        val remote = Endpoint("com.hsae.bluetoothsdk.IBluetoothManager") { code, _, reply ->
            assertEquals(7, code)
            if (refused) reply.writeException(SecurityException("synthetic"))
            else {
                reply.writeNoException()
                reply.writeInt(1)
            }
        }
        val manager = IBluetoothManager.Stub.asInterface(remote)
        assertThrows(SecurityException::class.java) { manager.powerStatus }
        refused = false
        assertEquals(1, manager.powerStatus)
    }

    @Test fun allHsaeCallbacksTravelThroughProxyAndDispatchToTheirOwnStubMethod() {
        val events = mutableListOf<String>()
        val sink = object : IBluetoothCallback.Stub() {
            override fun onPowerStateChanged(state: Int) { events += "power/$state" }
            override fun onBatterLevelChanged(level: Int) { events += "battery/$level" }
            override fun onSignelLevelChanged(level: Int) { events += "signal/$level" }
            override fun onDeviceNameChanged(name: String?) { events += "name/$name" }
            override fun onPairStateChanged(address: String?, state: Int) { events += "pair/$address/$state" }
            override fun onConnectStateChanged(profile: Int, status: Int, reason: Int) {
                events += "connect/$profile/$status/$reason"
            }
            override fun onDeviceConnectRequest(address: String?, name: String?, cod: Int, reason: Int) {
                events += "request/$address/$name/$cod/$reason"
            }
            override fun onDevicePairRequest(address: String?, name: String?, ssp: Boolean) {
                events += "confirm/$address/$name/$ssp"
            }
            override fun onDeviceInquiried(address: String?, name: String?, cod: Int, rssi: Int, complete: Boolean) {
                events += "inquiry/$address/$name/$cod/$rssi/$complete"
            }
            override fun onBtStateChanged(state: Int, name: String?) { events += "state/$state/$name" }
            override fun onServiceConnected() { events += "bound" }
            override fun onServiceDisconnected() { events += "gone" }
        }
        val bridge = Endpoint("com.hsae.bluetoothsdk.IBluetoothCallback") { code, data, reply ->
            data.setDataPosition(0)
            assertTrue(sink.onTransact(code, data, reply, 0))
        }
        with(IBluetoothCallback.Stub.asInterface(bridge)) {
            onPowerStateChanged(2)
            onBatterLevelChanged(8)
            onSignelLevelChanged(3)
            onDeviceNameChanged(null)
            onPairStateChanged("x", 5)
            onConnectStateChanged(7, 4, -2)
            onDeviceConnectRequest("a", "b", 2, 5)
            onDevicePairRequest("c", null, true)
            onDeviceInquiried("d", "e", 8, -31, false)
            onBtStateChanged(6, "f")
            onServiceConnected()
            onServiceDisconnected()
        }
        assertEquals((1..12).toList(), bridge.calls)
        assertEquals(listOf("power/2", "battery/8", "signal/3", "name/null", "pair/x/5",
            "connect/7/4/-2", "request/a/b/2/5", "confirm/c/null/true", "inquiry/d/e/8/-31/false",
            "state/6/f", "bound", "gone"), events)
    }

    private class Link(val socketOk: Boolean = true, val sppOk: Boolean = true) {
        var socket: IBinder? = null
        var spp: IBinder? = null
        var refuseUnregister = false
        var writeResult = 0
        var reportedBytes = 1
        val chunks = mutableListOf<Int>()
        var afterWrite: () -> Unit = {}
        val endpoint = Endpoint("com.anwsdk.service.IAnwPhoneLink") { code, data, reply ->
            if (refuseUnregister && code == 232) {
                assertSame(socket, data.readStrongBinder())
                reply.writeException(IllegalStateException("synthetic"))
            } else {
                reply.writeNoException()
                when (code) {
                    231 -> socket = requireNotNull(data.readStrongBinder())
                    232 -> assertSame(socket, data.readStrongBinder())
                    68 -> spp = requireNotNull(data.readStrongBinder())
                    69 -> assertSame(spp, data.readStrongBinder())
                    222 -> reply.writeInt(0)
                    62 -> {
                        assertEquals(16, data.createByteArray()!!.size)
                        reply.writeInt(0)
                    }
                    225, 64 -> {
                        if (code == 225) assertEquals(1, data.readInt())
                        assertEquals("test-peer", data.readString())
                        assertEquals(16, data.createByteArray()!!.size)
                        if (code == 225) {
                            assertEquals(0, data.readInt())
                            assertEquals(0L, data.readLong())
                            assertEquals(0L, data.readLong())
                        }
                        assertEquals(1, data.readInt())
                        val success = if (code == 225) socketOk else sppOk
                        reply.writeInt(if (success) 0 else -7)
                        reply.writeIntArray(intArrayOf(if (success) 7 else -1))
                    }
                    226, 65 -> {
                        assertEquals(7, data.readInt())
                        reply.writeInt(0)
                    }
                    227, 66 -> {
                        assertEquals(7, data.readInt())
                        val chunk = requireNotNull(data.createByteArray())
                        assertEquals(chunk.size, data.readInt())
                        assertEquals(1, data.readInt())
                        reply.writeInt(writeResult)
                        reply.writeIntArray(intArrayOf(reportedBytes))
                        chunks.add(chunk.size)
                        afterWrite()
                    }
                    else -> fail("Unexpected link request")
                }
            }
        }
        val context = FakeContext { endpoint }

        fun connect() = HsaeRfcommStream.connect(context, "test-peer", "00010203-0405-0607-0809-0a0b0c0d0e0f")
        fun viaSocket(index: Int, length: Int) =
            IAnwSocketDataCallBack.Stub.asInterface(socket).SocketDataIND(index, byteArrayOf(9, 8), length)
        fun viaSpp(index: Int, length: Int) =
            IAnwSPPDataCallBack.Stub.asInterface(spp).SPPDataIND(index, byteArrayOf(2, 3), length)
    }

    @Test fun socketChecksOwnershipAndLengthBeforeReadingThenClosesOnceEvenIfUnregisterFails() {
        val link = Link()
        val stream = link.connect()
        link.viaSocket(8, 2)
        link.viaSocket(7, 3)
        link.viaSocket(7, -1)
        assertNull(stream.recv(4, 0))
        link.viaSocket(7, 1)
        assertArrayEquals(byteArrayOf(9), stream.recv(4, 0))
        link.refuseUnregister = true
        stream.close()
        stream.close()
        link.viaSocket(7, 1)
        assertArrayEquals(byteArrayOf(), stream.recv(4, 0))
        assertEquals(listOf(231, 222, 225, 232, 226), link.endpoint.calls)
        assertEquals(link.context.attempts, link.context.released)
    }

    @Test fun sppFallbackUnregistersSocketAndRejectsItsLateCallbacksEvenForSameIndex() {
        val link = Link(socketOk = false)
        val stream = link.connect()
        link.viaSocket(7, 2)
        link.viaSpp(8, 1)
        link.viaSpp(7, 3)
        assertNull(stream.recv(4, 0))
        link.viaSpp(7, 2)
        assertArrayEquals(byteArrayOf(2, 3), stream.recv(4, 0))
        stream.close()
        assertEquals(listOf(231, 222, 225, 225, 232, 68, 62, 64, 69, 65), link.endpoint.calls)
        assertEquals(link.context.attempts, link.context.released)
    }

    @Test fun bothConnectModesFailingUnregisterEachCallbackAndReleaseTheBinding() {
        val link = Link(socketOk = false, sppOk = false)
        assertThrows(IOException::class.java) { link.connect() }
        link.viaSocket(7, 2)
        link.viaSpp(7, 2)
        assertEquals(listOf(231, 222, 225, 225, 232, 68, 62, 64, 62, 64, 69), link.endpoint.calls)
        assertEquals(link.context.attempts, link.context.released)
    }

    @Test fun serviceLossClosesTheReceiveSideAndNeverReusesTheOldIndex() {
        val link = Link()
        val stream = link.connect()
        val conn = link.context.attempts.single()
        conn.onServiceDisconnected(null)
        conn.onServiceConnected(null, link.endpoint)
        link.viaSocket(7, 2)
        assertArrayEquals(byteArrayOf(), stream.recv(4, 0))
        assertThrows(IOException::class.java) { stream.send(byteArrayOf(1)) }
        stream.close()
        assertEquals(listOf(231, 222, 225, 232), link.endpoint.calls)
        assertEquals(link.context.attempts, link.context.released)
    }

    @Test fun serviceLossDuringPartialWriteNeverSendsTheRemainderOnAReusedIndex() {
        val link = Link()
        val stream = link.connect()
        link.afterWrite = { link.context.attempts.single().onServiceDisconnected(null) }
        assertThrows(IOException::class.java) { stream.send(byteArrayOf(1, 2, 3)) }
        stream.close()
        assertEquals(listOf(3), link.chunks)
        assertEquals(listOf(231, 222, 225, 227, 232), link.endpoint.calls)
        assertEquals(link.context.attempts, link.context.released)
    }

    @Test fun writesHonorPartialCountsAndLegacyZeroCountAcrossChunkBoundary() {
        val link = Link(socketOk = false)
        val stream = link.connect()
        link.reportedBytes = 4095
        link.afterWrite = { link.reportedBytes = 0 }
        stream.send(ByteArray(4098))
        stream.close()
        assertEquals(listOf(4096, 3), link.chunks)
        assertEquals(2, link.endpoint.calls.count { it == 66 })
        assertEquals(link.context.attempts, link.context.released)
    }

    @Test fun negativeAndImpossibleWriteRepliesStopFurtherTrafficButAllowCleanup() {
        for ((status, written) in listOf(-7 to 1, 0 to -1, 0 to 2)) {
            val link = Link().apply {
                writeResult = status
                reportedBytes = written
            }
            val stream = link.connect()
            repeat(2) { assertThrows(IOException::class.java) { stream.send(byteArrayOf(9)) } }
            stream.close()
            assertEquals(listOf(231, 222, 225, 227, 232, 226), link.endpoint.calls)
            assertEquals(link.context.attempts, link.context.released)
        }
    }
}

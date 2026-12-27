package com.shilapi.xcertplay.bluetooth

import android.os.Binder
import android.os.Parcel
import com.anwsdk.service.IAnwPhoneLink
import com.anwsdk.service.IAnwSPPDataCallBack
import com.anwsdk.service.IAnwSocketDataCallBack
import com.hsae.bluetoothsdk.BluetoothConster
import com.hsae.bluetoothsdk.IBluetoothCallback
import com.hsae.bluetoothsdk.IBluetoothManager
import com.hsae.bluetoothsdk.bean.BluetoothDevice
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Modifier

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 26], manifest = Config.NONE)
class VendorJavaContractTest {
    // Mimic a remote Binder so asInterface must go through the production Proxy.
    // No service is looked up or bound and all payloads are synthetic.
    private class Endpoint(private val receive: (Int, Parcel, Parcel) -> Unit) : Binder() {
        // API 26 Binder.queryLocalInterface dereferences its descriptor even if unattached.
        override fun queryLocalInterface(descriptor: String): android.os.IInterface? = null

        var calls = 0
            private set

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            assertEquals(0, flags)
            receive(code, data, requireNotNull(reply))
            assertEquals(0, data.dataAvail())
            calls++
            return true
        }
    }

    @Test fun deviceWriterAndCreatorMatchIndependentParcelLayouts() {
        val parcel = Parcel.obtain()
        try {
            BluetoothDevice("test", "peer", 23, -68, 5).writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            assertEquals("test", parcel.readString())
            assertEquals("peer", parcel.readString())
            assertEquals(23, parcel.readInt())
            assertEquals(-68, parcel.readInt())
            assertEquals(5, parcel.readInt())
            assertEquals(0, parcel.dataAvail())
        } finally {
            parcel.recycle()
        }
        val incoming = Parcel.obtain()
        try {
            incoming.writeString(null)
            incoming.writeString("other")
            incoming.writeInt(41)
            incoming.writeInt(-31)
            incoming.writeInt(2)
            incoming.setDataPosition(0)
            val device = BluetoothDevice.CREATOR.createFromParcel(incoming)
            assertEquals(null, device.name)
            assertEquals("other", device.mac)
            assertEquals(41, device.getCOD())
            assertEquals(-31, device.getRSSI())
            assertEquals(2, device.status)
            assertEquals(0, incoming.dataAvail())
        } finally {
            incoming.recycle()
        }
    }

    @Test fun bluetoothManagerReadsTheTypedListOnTransaction27() {
        val remote = Endpoint { code, data, reply ->
            assertEquals(27, code)
            data.enforceInterface("com.hsae.bluetoothsdk.IBluetoothManager")
            reply.writeNoException()
            reply.writeTypedList(listOf(BluetoothDevice("test", "peer", 23, -68, 5)))
        }
        val device = IBluetoothManager.Stub.asInterface(remote).pairedDevices.single()
        assertEquals("peer", device.mac)
        assertEquals(BluetoothDevice.STATUS_CONNECTED, device.status)
        assertEquals(1, remote.calls)
    }

    @Test fun phoneLinkSocketAndSppWritesReadTheOutArrayAfterTheReturnCode() {
        val payload = byteArrayOf(1, 2, 3)
        val remote = Endpoint { code, data, reply ->
            data.enforceInterface("com.anwsdk.service.IAnwPhoneLink")
            val index = data.readInt()
            assertEquals(if (index == 7) 227 else 66, code)
            assertArrayEquals(payload, data.createByteArray())
            assertEquals(3, data.readInt())
            assertEquals(1, data.readInt())
            reply.writeNoException()
            reply.writeInt(0)
            reply.writeIntArray(intArrayOf(index - 6))
        }
        val phone = IAnwPhoneLink.Stub.asInterface(remote)
        val written = intArrayOf(0)
        assertEquals(0, phone.ANWBT_SocketWrite(7, payload, 3, written))
        assertEquals(1, written.single())
        assertEquals(0, phone.ANWBT_SPPWrite(8, payload, 3, written))
        assertEquals(2, written.single())
        assertEquals(2, remote.calls)
    }

    @Test fun bothDataProxiesDispatchThroughTheirOwnStubs() {
        val bytes = byteArrayOf(4, 5, 6)
        val received = mutableListOf<String>()
        val socket = object : IAnwSocketDataCallBack.Stub() {
            override fun SocketDataIND(index: Int, data: ByteArray?, length: Int) {
                assertArrayEquals(bytes, data)
                received.add("socket/$index/$length")
            }
        }
        val spp = object : IAnwSPPDataCallBack.Stub() {
            override fun SPPDataIND(index: Int, data: ByteArray?, length: Int) {
                assertArrayEquals(bytes, data)
                received.add("spp/$index/$length")
            }
        }
        val socketBridge = Endpoint { code, data, reply ->
            assertEquals(1, code)
            data.enforceInterface("com.anwsdk.service.IAnwSocketDataCallBack")
            data.setDataPosition(0)
            assertTrue(socket.onTransact(code, data, reply, 0))
        }
        val sppBridge = Endpoint { code, data, reply ->
            assertEquals(1, code)
            data.enforceInterface("com.anwsdk.service.IAnwSPPDataCallBack")
            data.setDataPosition(0)
            assertTrue(spp.onTransact(code, data, reply, 0))
        }
        IAnwSocketDataCallBack.Stub.asInterface(socketBridge).SocketDataIND(7, bytes, 2)
        IAnwSPPDataCallBack.Stub.asInterface(sppBridge).SPPDataIND(8, bytes, 3)
        assertEquals(listOf("socket/7/2", "spp/8/3"), received)
        assertEquals(1, socketBridge.calls)
        assertEquals(1, sppBridge.calls)
    }

    @Test fun vendorJvmNamesAndPublicConstantsRemainCompatible() {
        val registration = IBluetoothManager::class.java.getMethod("registCallback", IBluetoothCallback::class.java)
        assertEquals(Boolean::class.javaPrimitiveType, registration.returnType)
        for (name in listOf("onBatterLevelChanged", "onSignelLevelChanged")) {
            val callback = IBluetoothCallback::class.java.getMethod(name, Integer.TYPE)
            assertEquals(Void.TYPE, callback.returnType)
        }
        val constants = BluetoothConster::class.java
        assertEquals("com.hsae.bluetoothservice", constants.getField("PACKAGE_NAME").get(null))
        assertEquals("com.hsae.bluetoothsdk.IBluetoothManager", constants.getField("ACTION_BLUETOOTH_SETTING").get(null))
        assertEquals(2, BluetoothDevice.STATUS_PAIRED)
        assertEquals(2, BluetoothDevice.STATUS_DISCONNECTED)
        assertEquals(5, BluetoothDevice.STATUS_CONNECTED)
    }

    @Test fun usbHelperRetainsItsStaticEntryPointWithoutStartingAProcess() {
        val type = Class.forName("com.shilapi.xcertplay.usbbt.UsbDefaultGrantMain", false, javaClass.classLoader)
        val entry = type.getDeclaredMethod("main", Array<String>::class.java)
        assertTrue(Modifier.isPublic(type.modifiers))
        assertTrue(Modifier.isPublic(entry.modifiers))
        assertTrue(Modifier.isStatic(entry.modifiers))
        assertEquals(Void.TYPE, entry.returnType)
    }
}

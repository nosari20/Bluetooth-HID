package com.fnosari.bluetoothhid.services

import com.fnosari.bluetoothhid.connectivity.hid.HIDDevice.HIDDeviceExitCode
import com.fnosari.bluetoothhid.connectivity.hid.HIDReport
import org.junit.Assert.assertEquals
import org.junit.Test

class TransportPolicyTest {

    private val allEvents = listOf(
        BtEvent.AdapterOff,
        BtEvent.AppRegistered(true),
        BtEvent.AppRegistered(false),
        BtEvent.Error(HIDDeviceExitCode.ERROR_BLUETOOTH_NOT_ENABLED),
        BtEvent.HostConnecting,
        BtEvent.HostConnected,
        BtEvent.HostDisconnected,
    )

    @Test
    fun noUsb_everythingApplies() {
        for (active in listOf(null, Transport.BLUETOOTH)) {
            for (event in allEvents) {
                assertEquals("$active $event", BtAction.APPLY, TransportPolicy.onBluetoothEvent(active, event))
            }
        }
    }

    @Test
    fun usbActive_adapterOff_ignored() =
        assertEquals(BtAction.IGNORE, TransportPolicy.onBluetoothEvent(Transport.USB, BtEvent.AdapterOff))

    @Test
    fun usbActive_appRegistered_ignored() {
        assertEquals(BtAction.IGNORE, TransportPolicy.onBluetoothEvent(Transport.USB, BtEvent.AppRegistered(true)))
        assertEquals(BtAction.IGNORE, TransportPolicy.onBluetoothEvent(Transport.USB, BtEvent.AppRegistered(false)))
    }

    @Test
    fun usbActive_error_ignored() =
        assertEquals(
            BtAction.IGNORE,
            TransportPolicy.onBluetoothEvent(Transport.USB, BtEvent.Error(HIDDeviceExitCode.ERROR_BLUETOOTH_NOT_ENABLED)),
        )

    @Test
    fun usbActive_hostConnected_refused() {
        assertEquals(BtAction.REFUSE, TransportPolicy.onBluetoothEvent(Transport.USB, BtEvent.HostConnecting))
        assertEquals(BtAction.REFUSE, TransportPolicy.onBluetoothEvent(Transport.USB, BtEvent.HostConnected))
    }

    @Test
    fun usbActive_hostDisconnected_ignored() =
        assertEquals(BtAction.IGNORE, TransportPolicy.onBluetoothEvent(Transport.USB, BtEvent.HostDisconnected))

    @Test
    fun stateAfterUsb() {
        assertEquals(HIDState.Idle, TransportPolicy.stateAfterUsb(null))
        assertEquals(
            HIDState.Unavailable(HIDDeviceExitCode.ERROR_BLUETOOTH_NOT_ENABLED),
            TransportPolicy.stateAfterUsb(HIDDeviceExitCode.ERROR_BLUETOOTH_NOT_ENABLED),
        )
    }

    @Test
    fun usbConfigured_releasesEveryReportType() = assertEquals(
        listOf(HIDReport.Keyboard.RELEASE, HIDReport.Mouse(0), HIDReport.Consumer.RELEASE),
        TransportPolicy.releasesOnUsbConfigured,
    )
}

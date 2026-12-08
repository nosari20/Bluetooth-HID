package com.fnosari.bluetoothhid.services

import com.fnosari.bluetoothhid.connectivity.hid.HIDDevice.HIDDeviceExitCode
import com.fnosari.bluetoothhid.connectivity.hid.HIDReport

enum class Transport { BLUETOOTH, USB }

/** Bluetooth-side events that could disturb an active USB session. */
sealed class BtEvent {
    data object AdapterOff : BtEvent()
    data class AppRegistered(val registered: Boolean) : BtEvent()
    data class Error(val code: HIDDeviceExitCode) : BtEvent()
    data object HostConnecting : BtEvent()
    data object HostConnected : BtEvent()
    data object HostDisconnected : BtEvent()
}

enum class BtAction { APPLY, IGNORE, REFUSE }

/** Decides what a Bluetooth event does while USB may be the active transport. */
object TransportPolicy {

    fun onBluetoothEvent(active: Transport?, event: BtEvent): BtAction = when {
        active != Transport.USB -> BtAction.APPLY
        event is BtEvent.HostConnecting || event is BtEvent.HostConnected -> BtAction.REFUSE
        else -> BtAction.IGNORE
    }

    /**
     * Sent when the USB host (re)configures us, e.g. on resume from sleep: a key-down
     * that was blocked in the gadget while the host slept is delivered then, after the
     * app's own all-keys-up already failed. Releases every report type.
     */
    val releasesOnUsbConfigured: List<HIDReport> =
        listOf(HIDReport.Keyboard.RELEASE, HIDReport.Mouse(0), HIDReport.Consumer.RELEASE)

    /** State to show once USB stops: Bluetooth's own state, not the USB one. */
    fun stateAfterUsb(bluetoothError: HIDDeviceExitCode?): HIDState =
        if (bluetoothError == null) HIDState.Idle else HIDState.Unavailable(bluetoothError)
}

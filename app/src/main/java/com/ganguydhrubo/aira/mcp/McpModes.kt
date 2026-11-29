package com.ganguydhrubo.aira.mcp

import com.ganguydhrubo.aira.settings.McpSettings
import com.ganguydhrubo.aira.settings.McpUsbSettings
import com.ganguydhrubo.aira.settings.RelaySettings

/**
 * Local listening shared by the LAN and USB: when the LAN is on it binds all network interfaces, and when only USB is on it binds only the loopback.
 * The remote gateway uses an independent outbound channel and does not change the local listening scope; the three switches each manage their own, and "Turn off" on the notification turns them off together.
 * It does not touch Android interfaces and is tested on the computer.
 */
object McpModes {
    /** The computer turns the USB mode on through adb (`am start-foreground-service -a`). */
    const val ACTION_USB_ON = "com.ganguydhrubo.aira.mcp.USB_ON"
    /** The computer turns the USB mode off through adb. */
    const val ACTION_USB_OFF = "com.ganguydhrubo.aira.mcp.USB_OFF"
    /** "Turn off" on the notification: both local listening and the remote channel are turned off. */
    const val ACTION_TURN_OFF = "com.ganguydhrubo.aira.mcp.TURN_OFF"

    enum class Listen { Off, LoopbackOnly, PrivateNetworks }

    fun listen(network: Boolean, usb: Boolean): Listen = when {
        network -> Listen.PrivateNetworks
        usb -> Listen.LoopbackOnly
        else -> Listen.Off
    }

    /** Which switch the action the service received changes; other actions (including no action) change nothing and just follow the current state of the switches. */
    fun apply(action: String?, network: McpSettings, usb: McpUsbSettings, relay: RelaySettings? = null) {
        when (action) {
            ACTION_USB_ON -> usb.enable()
            ACTION_USB_OFF -> usb.disable()
            ACTION_TURN_OFF -> {
                try { network.setEnabled(false) }
                finally { try { usb.disable() } finally { relay?.setEnabled(false) } }
            }
        }
    }
}

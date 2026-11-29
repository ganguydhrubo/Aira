package com.ganguydhrubo.aira.cap.phone.setup

import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings

/**
 * The system switches the guide needs to look at, and the Intents that jump to the matching settings pages.
 * "USB debugging" and "wireless debugging" have no public jump entry: go into developer options and highlight that row the way stock settings does; a phone that does not recognise this argument stays at the top of developer options.
 */
object DeveloperSettings {
    /** Stock global settings items; not public constants, read by name. */
    const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
    /** The key of the "wireless debugging" row in stock developer options, used for highlighting. */
    private const val WIRELESS_DEBUGGING_KEY = "toggle_adb_wireless"
    /** The key of the "USB debugging" row in stock developer options. */
    private const val USB_DEBUGGING_KEY = "enable_adb"
    private const val EXTRA_FRAGMENT_ARG_KEY = ":settings:fragment_args_key"
    private const val EXTRA_SHOW_FRAGMENT_ARGS = ":settings:show_fragment_args"

    val developerOptionsUri: Uri = Settings.Global.getUriFor(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)
    val wirelessDebuggingUri: Uri = Settings.Global.getUriFor(ADB_WIFI_ENABLED)
    val usbDebuggingUri: Uri = Settings.Global.getUriFor(Settings.Global.ADB_ENABLED)

    fun developerOptions(cr: ContentResolver): Boolean =
        Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    /** Never written for this item (never turned on) counts as off; phones where it cannot be read accurately are covered by "I have turned it on" on the guide page. */
    fun wirelessDebugging(cr: ContentResolver): Boolean = Settings.Global.getInt(cr, ADB_WIFI_ENABLED, 0) == 1

    /**
     * The system has no wireless debugging item. Stock Android (from Android 11) always writes this setting as 0 or 1 by the current state at boot, so it can be read whether on or off;
     * if the item has never existed, the system does not ship wireless debugging. An error when reading (the system does not allow reading) draws no conclusion and counts as present.
     */
    fun wirelessDebuggingMissing(cr: ContentResolver): Boolean =
        runCatching { Settings.Global.getString(cr, ADB_WIFI_ENABLED) == null }.getOrDefault(false)

    /**
     * The "Developer options" page cannot be opened on the system: the jump Intent has no page to take it (some runtime environments do not ship Android's system settings).
     * If it cannot be asked (the system does not allow asking) no conclusion is drawn and it counts as present.
     */
    fun developerOptionsPageMissing(pm: PackageManager): Boolean =
        runCatching { pm.resolveActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), 0) == null }.getOrDefault(false)

    /**
     * Turns the wireless debugging switch on (needs the authorisation to modify system settings). A refused write (throws or returns false) returns false;
     * after it is written the system may still flip it back at once (see [com.ganguydhrubo.aira.core.device.shell.WirelessDebuggingAutoOn]), so the caller reads again.
     */
    fun turnOnWirelessDebugging(cr: ContentResolver): Boolean =
        runCatching { Settings.Global.putInt(cr, ADB_WIFI_ENABLED, 1) }.getOrDefault(false)

    /**
     * Turns the wireless debugging switch off (needs the authorisation to modify system settings, the same path as turning on).
     * Only the switch is turned off, and pairing is not removed: the pairing key, port cache and the authorisation record in the system are all kept,
     * and when it is turned on again the paired connection is used to reconnect directly, with no need to pair again. A refused write returns false.
     */
    fun turnOffWirelessDebugging(cr: ContentResolver): Boolean =
        runCatching { Settings.Global.putInt(cr, ADB_WIFI_ENABLED, 0) }.getOrDefault(false)

    fun usbDebugging(cr: ContentResolver): Boolean = Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) == 1

    /** "About phone", where the version number is (on some phones it is under "Software information" below it). */
    fun aboutPhone(): List<Intent> = listOf(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS), Intent(Settings.ACTION_SETTINGS))

    fun developerOptionsPage(): List<Intent> = listOf(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), Intent(Settings.ACTION_SETTINGS))

    fun usbDebuggingPage(): List<Intent> = highlighted(USB_DEBUGGING_KEY)

    fun wirelessDebuggingPage(): List<Intent> = highlighted(WIRELESS_DEBUGGING_KEY)

    private fun highlighted(key: String): List<Intent> {
        val highlight = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(EXTRA_FRAGMENT_ARG_KEY, key)
            .putExtra(EXTRA_SHOW_FRAGMENT_ARGS, Bundle().apply { putString(EXTRA_FRAGMENT_ARG_KEY, key) })
        return listOf(highlight) + developerOptionsPage()
    }

    fun wifiPage(): List<Intent> = listOf(Intent(Settings.ACTION_WIFI_SETTINGS), Intent(Settings.ACTION_SETTINGS))
}

package com.ganguydhrubo.aira.voice

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.provider.Settings

/** Whether the app a recognition service lives in has the recording permission. It and Aira are two apps, each with its own permissions. */
enum class ServiceMic {
    /** Requested and also granted. */
    Granted,
    /** Requested but not granted: it cannot record. */
    Missing,
    /** The recording permission was not requested (it may get audio by other means): no conclusion is drawn. */
    NotRequested,
    /** Cannot be found out (this app cannot be seen, or the query failed). */
    Unknown,
}

/** The recognition service lacking the recording permission: [packageName] is for "Go to settings", and [label] is its name in the system, for people to read. */
data class SpeechServiceTarget(val packageName: String, val label: String)

/**
 * When a recognition service says "no permission", tells who lacks the permission. Aira's recording permission was granted, but the recognition service (another app) does not have its own, so it still cannot record -
 * and then sending the user to Aira's permission page would point to the wrong place.
 *
 * It says the recognition service lacks the permission only when all three are certain: Aira itself has the recording permission; which service was used this time can be identified; that app requested the recording permission but did not get it.
 * If any one is uncertain no such conclusion is drawn, and the original wording is kept. It only queries, and does not request or grant permissions for another app.
 */
object SpeechServiceMic {
    /** The key of the "default recognition service" in system settings: there is no public constant, and the system allows apps to read it. */
    private const val DEFAULT_SERVICE = "voice_recognition_service"
    private const val LABEL_MAX = 40

    /** Reads the recording permission status from the permissions an app requested and their respective flags. */
    fun of(requested: Array<String>?, flags: IntArray?): ServiceMic {
        val i = requested?.indexOf(Manifest.permission.RECORD_AUDIO) ?: -1
        if (i < 0) return ServiceMic.NotRequested
        val flag = flags?.getOrNull(i) ?: return ServiceMic.Unknown
        return if (flag and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0) ServiceMic.Granted else ServiceMic.Missing
    }

    /**
     * Which app's service this recognition used. The one named is it ([namedPackage]); if none was named it is the system's default recognition service ([defaultPackage],
     * null when not set or unreadable); on-device recognition ([onDevice]) uses a service designated inside the system, and from outside it cannot be told which. null when it cannot be identified, and the first registered one is not used to guess.
     */
    fun used(namedPackage: String?, onDevice: Boolean, defaultPackage: () -> String?): String? =
        if (onDevice) null else namedPackage ?: defaultPackage()

    /** Gives the recognition service when it is concluded to lack the recording permission; null when one thing is uncertain (see the class comment). */
    fun missing(selfGranted: Boolean, servicePackage: String?, state: (String) -> ServiceMic, label: (String) -> String): SpeechServiceTarget? {
        if (!selfGranted || servicePackage.isNullOrBlank()) return null
        if (state(servicePackage) != ServiceMic.Missing) return null
        return SpeechServiceTarget(servicePackage, label(servicePackage))
    }

    /** [missing] connected to the system: [namedPackage] and [onDevice] are the entry actually used by this recognition. */
    fun missing(context: Context, namedPackage: String?, onDevice: Boolean): SpeechServiceTarget? = missing(
        selfGranted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        servicePackage = used(namedPackage, onDevice) { defaultService(context)?.packageName },
        state = { state(context, it) },
        label = { label(context, it) },
    )

    /** The default recognition service set by the system; null when not set or unreadable. */
    fun defaultService(context: Context): ComponentName? = try {
        Settings.Secure.getString(context.contentResolver, DEFAULT_SERVICE)?.takeIf { it.isNotBlank() }?.let(ComponentName::unflattenFromString)
    } catch (_: Exception) {
        null
    }

    fun state(context: Context, packageName: String): ServiceMic = try {
        val info = context.packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
        of(info.requestedPermissions, info.requestedPermissionsFlags)
    } catch (_: Exception) {
        ServiceMic.Unknown
    }

    /** This app's name in the system (chosen by the other app itself, shown only as plain text, shortened); the package name is used when it cannot be obtained. */
    fun label(context: Context, packageName: String): String = try {
        val pm = context.packageManager
        clean(pm.getApplicationInfo(packageName, 0).loadLabel(pm).toString()).ifEmpty { packageName }
    } catch (_: Exception) {
        packageName
    }

    internal fun clean(label: String): String = label.replace(Regex("\\s+"), " ").trim().take(LABEL_MAX)
}

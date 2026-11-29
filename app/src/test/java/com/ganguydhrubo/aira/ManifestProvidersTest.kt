package com.ganguydhrubo.aira

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Configurations in the manifest that would crash the process at start are caught on the computer first (the kind that would show up only on a real device). */
class ManifestProvidersTest {

    private val androidNs = "http://schemas.android.com/apk/res/android"

    @Test
    fun fileProvidersGrantUriPermissionsAndStayPrivate() {
        val manifest = File("src/main/AndroidManifest.xml")
        assertTrue("manifest not found from ${File(".").absolutePath}", manifest.exists())
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(manifest)
        val providers = doc.getElementsByTagName("provider")
        var fileProviders = 0
        for (i in 0 until providers.length) {
            val p = providers.item(i) as Element
            val metas = p.getElementsByTagName("meta-data")
            val isFileProvider = (0 until metas.length).any {
                (metas.item(it) as Element).getAttributeNS(androidNs, "name") == "android.support.FILE_PROVIDER_PATHS"
            }
            if (!isFileProvider) continue
            fileProviders++
            val name = p.getAttributeNS(androidNs, "name")
            // FileProvider.attachInfo throws SecurityException when grantUriPermissions is not true, and the process cannot start
            assertEquals("$name grantUriPermissions", "true", p.getAttributeNS(androidNs, "grantUriPermissions"))
            assertEquals("$name exported", "false", p.getAttributeNS(androidNs, "exported"))
        }
        assertTrue("expected at least one FileProvider", fileProviders > 0)
    }

    @Test
    fun helperHandoffProviderIsOnlyReachableWithShellLevelPermission() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val providers = doc.getElementsByTagName("provider")
        val p = (0 until providers.length).map { providers.item(it) as Element }
            .single { it.getAttributeNS(androidNs, "name") == ".shell.HelperHandoffProvider" }
        // The shell must be able to call it; an ordinary App does not have this permission and cannot even get the provider
        assertEquals("true", p.getAttributeNS(androidNs, "exported"))
        assertEquals("android.permission.INTERACT_ACROSS_USERS_FULL", p.getAttributeNS(androidNs, "permission"))
        assertEquals("\${applicationId}.helper", p.getAttributeNS(androidNs, "authorities"))
    }

    /** The computer connection's service is exposed only so that adb shell can start it: an ordinary App does not have this permission, and can neither start it nor switch the USB mode. */
    @Test
    fun computerAccessServiceIsOnlyStartableWithShellLevelPermission() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val services = doc.getElementsByTagName("service")
        val s = (0 until services.length).map { services.item(it) as Element }
            .single { it.getAttributeNS(androidNs, "name") == ".mcp.McpService" }
        assertEquals("true", s.getAttributeNS(androidNs, "exported"))
        assertEquals("android.permission.INTERACT_ACROSS_USERS_FULL", s.getAttributeNS(androidNs, "permission"))
        assertEquals("specialUse", s.getAttributeNS(androidNs, "foregroundServiceType"))
        // No intent-filter: it can be started only explicitly by component name
        assertEquals(0, s.getElementsByTagName("intent-filter").length)
    }

    @Test
    fun standbyRecoveryServiceOnlyAcceptsSystemJobBinding() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val services = doc.getElementsByTagName("service")
        val service = (0 until services.length).map { services.item(it) as Element }
            .single { it.getAttributeNS(androidNs, "name") == ".calls.CallStandbyRecoveryJob" }
        assertEquals("false", service.getAttributeNS(androidNs, "exported"))
        assertEquals("android.permission.BIND_JOB_SERVICE", service.getAttributeNS(androidNs, "permission"))
    }

    /** Every component registered in the manifest can be found as a class by its full name (an entry whose code was moved keeps a thin shell of the same name). */
    @Test
    fun everyComponentClassExists() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val names = listOf("application", "activity", "service", "receiver", "provider").flatMap { tag ->
            val nodes = doc.getElementsByTagName(tag)
            (0 until nodes.length).map { (nodes.item(it) as Element).getAttributeNS(androidNs, "name") }
        }
        assertTrue(names.size > 5)
        for (n in names) {
            val full = if (n.startsWith(".")) "com.ganguydhrubo.aira$n" else n
            assertTrue("$full is not a class", runCatching { Class.forName(full, false, javaClass.classLoader) }.isSuccess)
        }
    }

    /**
     * The pages and services in the test APK's manifest run in the test package's own process, where there is no Kotlin standard library (dependencies duplicated with the App are not packed into the test APK):
     * each one must have a Java source file of the same name. If the class name does not match or it is written in Kotlin, on a real device it crashes as soon as it opens, and the screen read gets only an empty screen.
     */
    @Test
    fun testApkComponentsAreJavaClassesWithMatchingNames() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/androidTest/AndroidManifest.xml"))
        val names = listOf("activity", "service", "receiver", "provider").flatMap { tag ->
            val nodes = doc.getElementsByTagName(tag)
            (0 until nodes.length).map { (nodes.item(it) as Element).getAttributeNS(androidNs, "name") }
        }
        assertTrue(names.isNotEmpty())
        for (n in names) {
            val path = "src/androidTest/java/${n.replace('.', '/')}"
            assertTrue("$n has no Java source at $path.java", File("$path.java").isFile)
        }
    }

    /**
     * Photo attachments go through the system camera: the camera is declared as used but not required (devices without a camera install as usual). This declaration must not be removed:
     * some systems classify apps by APK features, and without it Aira might be treated as a game and have its refresh rate limited.
     */
    @Test
    fun cameraIsDeclaredAsOptionalFeature() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val features = doc.getElementsByTagName("uses-feature")
        val camera = (0 until features.length).map { features.item(it) as Element }
            .singleOrNull { it.getAttributeNS(androidNs, "name") == "android.hardware.camera" }
        assertTrue("uses-feature android.hardware.camera is missing", camera != null)
        assertEquals("false", camera!!.getAttributeNS(androidNs, "required"))
    }

    /**
     * The location permission implies "location hardware is required"; web location is not a required feature, so it is declared not required, and a device without GPS can still install it.
     */
    @Test
    fun locationIsDeclaredAsAnOptionalFeature() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val nodes = doc.getElementsByTagName("uses-feature")
        val features = (0 until nodes.length).map { nodes.item(it) as Element }
            .associateBy { it.getAttributeNS(androidNs, "name") }
        for (name in listOf("android.hardware.location", "android.hardware.location.gps")) {
            val feature = features[name]
            assertTrue("uses-feature $name is missing", feature != null)
            assertEquals(name, "false", feature!!.getAttributeNS(androidNs, "required"))
        }
    }

    /**
     * The compatibility self-check test page is exposed only so that the built-in helper (shell) can open it: the caller must hold INTERACT_ACROSS_USERS_FULL, and an ordinary App cannot open it;
     * it has no intent-filter and can be opened only by component name; it is a task of its own and does not enter recent tasks. The class name the helper recognises matches the manifest.
     */
    @Test
    fun selfCheckTargetIsOnlyStartableWithShellLevelPermission() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val activities = doc.getElementsByTagName("activity")
        val a = (0 until activities.length).map { activities.item(it) as Element }
            .single { it.getAttributeNS(androidNs, "name") == ".selfcheck.SelfCheckTargetActivity" }
        assertEquals("true", a.getAttributeNS(androidNs, "exported"))
        assertEquals("android.permission.INTERACT_ACROSS_USERS_FULL", a.getAttributeNS(androidNs, "permission"))
        assertEquals(0, a.getElementsByTagName("intent-filter").length)
        assertEquals(com.ganguydhrubo.aira.cap.phone.shell.SystemIntents.OWN_PAGE_CLASS, "com.ganguydhrubo.aira" + a.getAttributeNS(androidNs, "name"))
        assertEquals("true", a.getAttributeNS(androidNs, "excludeFromRecents"))
        assertTrue(a.hasAttributeNS(androidNs, "taskAffinity"))
        assertEquals("", a.getAttributeNS(androidNs, "taskAffinity"))
    }

    @Test fun capsuleTileIsBoundOnlyByAndroidQuickSettings() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val services = doc.getElementsByTagName("service")
        val tile = (0 until services.length).map { services.item(it) as Element }
            .single { it.getAttributeNS(androidNs, "name") == ".capsule.CapsuleTileService" }
        assertEquals("false", tile.getAttributeNS(androidNs, "enabled"))
        assertEquals("true", tile.getAttributeNS(androidNs, "exported"))
        assertEquals("@string/capsule_tile_label", tile.getAttributeNS(androidNs, "label"))
        assertEquals("@drawable/ic_notification", tile.getAttributeNS(androidNs, "icon"))
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", tile.getAttributeNS(androidNs, "permission"))
        val actions = tile.getElementsByTagName("action")
        assertEquals(1, actions.length)
        assertEquals("android.service.quicksettings.action.QS_TILE",
            (actions.item(0) as Element).getAttributeNS(androidNs, "name"))
    }

    @Test fun capsuleTileRuntimeKeepsTheSameSystemSafeIcon() {
        val service = File("src/main/java/com/ganguydhrubo/aira/capsule/CapsuleTileService.kt").readText()
        assertTrue(service.contains("Icon.createWithResource(this, R.drawable.ic_notification)"))
        assertTrue(!service.contains("Icon.createWithResource(this, R.mipmap.ic_launcher)"))
    }

    @Test fun capsuleTileLongPressOpensAiraInsteadOfAppDetails() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val activities = doc.getElementsByTagName("activity")
        val main = (0 until activities.length).map { activities.item(it) as Element }
            .single { it.getAttributeNS(androidNs, "name") == ".ui.MainActivity" }
        val filters = main.getElementsByTagName("intent-filter")
        val preferences = (0 until filters.length).map { filters.item(it) as Element }.single { filter ->
            val actions = filter.getElementsByTagName("action")
            (0 until actions.length).any {
                (actions.item(it) as Element).getAttributeNS(androidNs, "name") ==
                    "android.service.quicksettings.action.QS_TILE_PREFERENCES"
            }
        }
        val categories = preferences.getElementsByTagName("category")
        assertTrue((0 until categories.length).any {
            (categories.item(it) as Element).getAttributeNS(androidNs, "name") == "android.intent.category.DEFAULT"
        })
    }

    @Test fun mainActivityAcceptsSingleAndMultipleSharedFiles() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val activities = doc.getElementsByTagName("activity")
        val main = (0 until activities.length).map { activities.item(it) as Element }
            .single { it.getAttributeNS(androidNs, "name") == ".ui.MainActivity" }
        val filters = main.getElementsByTagName("intent-filter")
        for (actionName in listOf("android.intent.action.SEND", "android.intent.action.SEND_MULTIPLE")) {
            val matching = (0 until filters.length).map { filters.item(it) as Element }.filter { filter ->
                val actions = filter.getElementsByTagName("action")
                (0 until actions.length).any { (actions.item(it) as Element).getAttributeNS(androidNs, "name") == actionName }
            }
            assertEquals("Expected one intent-filter for $actionName", 1, matching.size)
            val filter = matching.single()
            val categories = filter.getElementsByTagName("category")
            assertTrue((0 until categories.length).any {
                (categories.item(it) as Element).getAttributeNS(androidNs, "name") == "android.intent.category.DEFAULT"
            })
            val data = filter.getElementsByTagName("data")
            assertTrue((0 until data.length).any {
                (data.item(it) as Element).getAttributeNS(androidNs, "mimeType") == "*/*"
            })
        }
    }

    /** The built-in helper process starts it by this full name. */
    @Test
    fun helperEntryClassExists() {
        val c = Class.forName(com.ganguydhrubo.aira.core.device.shell.HelperHandoff.HELPER_CLASS, false, javaClass.classLoader)
        assertTrue(c.methods.any { it.name == "main" && java.lang.reflect.Modifier.isStatic(it.modifiers) })
    }
}

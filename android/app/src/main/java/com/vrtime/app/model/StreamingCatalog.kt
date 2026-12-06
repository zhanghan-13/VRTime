package com.vrtime.app.model

import android.os.Build

/**
 * Curated package catalog verified on real Meta Quest (Horizon OS) and PICO 4 Ultra (PICO OS).
 * - Explicitly whitelists PCVR streaming apps (including PICO 互联 `com.picovr.picostreamassistant`
 *   and Meta Quest Link `com.oculus.xrstreamingclient`).
 * - Excludes noisy OS launchers, shells, overlays, settings, stores, and scene backgrounds.
 */
object StreamingCatalog {

    val builtInStreamingPackages: Map<String, String> = mapOf(
        // Virtual Desktop (Quest & PICO)
        "VirtualDesktop.Android" to "Virtual Desktop",
        "com.VirtualDesktop.Android" to "Virtual Desktop",
        "com.guy.virtualdesktop" to "Virtual Desktop",
        // Valve Steam Link
        "com.valvesoftware.steamlinkvr" to "Steam Link",
        "com.valvesoftware.steamlink" to "Steam Link",
        // Meta Quest Link / Air Link / Remote Desktop (system components — must be whitelisted!)
        "com.oculus.xrstreamingclient" to "Meta Quest Link / Air Link",
        "com.oculus.link" to "Meta Quest Link",
        "com.oculus.remotedesktop" to "Meta Remote Desktop",
        // PICO Connect / PICO 互联 (verified real package name on PICO 4 Ultra!)
        "com.picovr.picostreamassistant" to "PICO 互联",
        "com.picovr.streamingassistant" to "PICO 互联",
        "com.pvr.streamingassistant" to "PICO 互联",
        "com.pico.connect" to "PICO Connect",
        "com.bytedance.pico.connect" to "PICO Connect",
        // ALVR (open-source PCVR streamer)
        "alvr.client" to "ALVR",
        "alvr.client.stable" to "ALVR",
        "alvr.client.nightly" to "ALVR Nightly",
        // Immersed / Moonlight
        "com.immersed.Immersed" to "Immersed",
        "com.limelight" to "Moonlight"
    )

    private val ignoredExactPackages: Set<String> = setOf(
        "com.vrtime.app",
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.launcher",
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher",
        "com.android.vending",
        "com.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.android.intentresolver",
        "com.smartisanos.appstore",
        // Meta Quest Horizon OS shells, panels & Home World widgets (verified on Meta Quest 3 / Android 14)
        "com.oculus.vrshell",
        "com.oculus.vrshell.desktop",
        "com.oculus.shellenv",
        "com.oculus.systemux",
        "com.oculus.systemdriver",
        "com.oculus.systemutilities",
        "com.oculus.guardian",
        "com.oculus.ocms",
        "com.oculus.updater",
        "com.oculus.horizon",
        "com.oculus.store",
        "com.oculus.socialplatform",
        "com.oculus.avatareditor",
        "com.oculus.firsttimenux",
        "com.oculus.vralertservice",
        "com.oculus.hzosgallery",
        "com.oculus.horizonmediaplayer",
        "com.oculus.integrity",
        "com.oculus.accountscenter",
        "com.oculus.igvr",
        "com.oculus.thvr",
        "com.oculus.tv",
        "com.oculus.os.settings",
        "com.meta.horizon.systemux",
        "com.meta.handseducationmodule",
        "com.meta.rl.trust.service",
        // PICO OS shells, overlays & utilities (verified on PICO 4 Ultra / A9210)
        "com.pvr.launcher",
        "com.pvr.home",
        "com.pvr.tobhome",
        "com.pvr.vrshell",
        "com.pvr.swift",
        "com.pvr.shortcut",
        "com.pvr.appmanager",
        "com.pvr.filemanager",
        "com.pvr.scenemanager",
        "com.pvr.roomcapture",
        "com.pvr.seethrough.setting",
        "com.pvr.avatareditor",
        "com.pvr.picocast",
        "com.pvr.camera",
        "com.pvr.boundary",
        "com.pvr.settings",
        "com.pvr.tobactivate",
        "com.pvr.tobservice",
        "com.pvr.verify",
        "com.pvr.configuration",
        "com.picoxr.xrshell",
        "com.picoxr.mirrorcast",
        "com.picopui.im",
        "com.picovr.launcher",
        "com.picovr.home",
        "com.picovr.settings",
        "com.picovr.systemui",
        "com.picovr.systemext",
        "com.picovr.boundary",
        "com.picovr.store",
        "com.picovr.updatesystem",
        "com.picovr.firmwareupdate",
        "com.picovr.preview",
        "com.picovr.provision",
        "com.picovr.vrusercenter",
        "com.picovr.tobvrusercenter",
        "com.picovr.gallery_local",
        "com.picovr.guide",
        "com.picovr.share",
        "com.picovr.mdm",
        "com.picovr.keyguard",
        "com.pico.gallery",
        "com.pico.mrservice",
        "com.pico.syshub",
        "com.pico.developerhubservice",
        "com.pico.performancetool",
        "com.bytedance.pico.launcher",
        "com.bytedance.pico.matrix",
        "com.bytedance.pico.screencapture",
        "com.bytedance.pico.inputmethod",
        "com.bytedance.os.feedback"
    )

    private val ignoredPrefixes: List<String> = listOf(
        "com.android.providers.",
        "com.android.internal.",
        "com.oculus.os.",
        "com.oculus.panelapp.",
        "com.picovr.wing.",
        "com.pvr.service."
    )

    private val knownAppAliases: Map<String, String> = mapOf(
        // Meta Quest Store apps whose APK android:label is an internal dev codename
        "com.camouflaj.manta" to "Batman: Arkham Shadow",
        "com.Sanzaru.Wrath2" to "Asgard's Wrath 2",
        "com.Ubisoft.ACNexusVR" to "Assassin's Creed Nexus VR",
        "com.odders.shapeit" to "Les Mills Bodycombat",
        "com.oculus.browser" to "Meta Quest Browser",
        "com.google.android.apps.youtube.vr.oculus" to "YouTube VR"
    )

    private val friendlyModelMap: Map<String, String> = mapOf(
        "a9210" to "PICO 4 Ultra",
        "a921h" to "PICO 4 Ultra",
        "sparrow" to "PICO 4 Ultra",
        "a8110" to "PICO 4",
        "a8150" to "PICO 4 Pro",
        "a7h10" to "PICO Neo 3",
        "eureka" to "Meta Quest 3",
        "panther" to "Meta Quest 3S",
        "hollywood" to "Meta Quest 2",
        "seacliff" to "Meta Quest Pro"
    )

    fun isStreamingPackage(packageName: String, customPackages: Set<String> = emptySet()): Boolean {
        if (builtInStreamingPackages.containsKey(packageName)) return true
        if (customPackages.any { it.equals(packageName, ignoreCase = true) }) return true
        val lower = packageName.lowercase()
        return lower.contains("virtualdesktop") ||
            lower.contains("steamlink") ||
            lower.contains("streamingassistant") ||
            lower.contains("picostreamassistant") ||
            lower.contains("xrstreamingclient") ||
            lower.startsWith("alvr.client")
    }

    fun streamingLabelFor(packageName: String, fallbackName: String): String {
        builtInStreamingPackages[packageName]?.let { return it }
        return fallbackName.ifBlank { packageName }
    }

    fun friendlyAppNameFor(packageName: String, fallbackName: String): String {
        knownAppAliases[packageName]?.let { return it }
        return fallbackName.ifBlank { packageName }
    }

    fun shouldIgnorePackage(packageName: String, customStreamingPackages: Set<String> = emptySet()): Boolean {
        if (packageName.isBlank()) return true
        // Streaming packages are ALWAYS tracked even if they live under com.oculus.* or com.picovr.*
        if (isStreamingPackage(packageName, customStreamingPackages)) return false
        if (ignoredExactPackages.contains(packageName)) return true
        if (packageName.endsWith(".scene")) return true
        return ignoredPrefixes.any { packageName.startsWith(it) }
    }

    fun detectCurrentPlatform(): DevicePlatform {
        val fingerprint = "${Build.MANUFACTURER} ${Build.BRAND} ${Build.MODEL} ${Build.PRODUCT}".lowercase()
        return when {
            fingerprint.contains("oculus") || fingerprint.contains("meta") || fingerprint.contains("quest") ->
                DevicePlatform.QUEST
            fingerprint.contains("pico") || fingerprint.contains("bytedance") ->
                DevicePlatform.PICO
            else -> DevicePlatform.ANDROID
        }
    }

    fun defaultDeviceName(): String {
        val model = Build.MODEL.orEmpty().trim()
        val product = Build.PRODUCT.orEmpty().trim()
        friendlyModelMap[model.lowercase()]?.let { return it }
        friendlyModelMap[product.lowercase()]?.let { return it }
        val platform = detectCurrentPlatform()
        return when {
            model.isNotBlank() && platform == DevicePlatform.QUEST -> "Meta $model".replace("Meta Meta", "Meta")
            model.isNotBlank() && platform == DevicePlatform.PICO -> if (model.contains("PICO", ignoreCase = true)) model else "PICO $model"
            model.isNotBlank() -> model
            else -> "VR 头显"
        }
    }
}

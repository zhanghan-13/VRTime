package com.vrtime.app.model

import android.os.Build

/**
 * Curated package catalog for Meta Quest (Horizon OS) and PICO (PICO OS).
 * - Explicitly whitelists PCVR streaming apps (including system-level Quest Link / PICO Connect).
 * - Excludes noisy OS launchers, overlays, guardian shells, and settings menus.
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
        // Meta Quest Link / Air Link (system component — must be whitelisted!)
        "com.oculus.xrstreamingclient" to "Meta Quest Link / Air Link",
        "com.oculus.link" to "Meta Quest Link",
        // PICO Connect / PICO 互联 / Streaming Assistant
        "com.picovr.streamingassistant" to "PICO 互联",
        "com.pvr.streamingassistant" to "PICO 互联",
        "com.pico.connect" to "PICO Connect",
        "com.bytedance.pico.connect" to "PICO Connect",
        // ALVR (open-source PCVR streamer)
        "alvr.client" to "ALVR",
        "alvr.client.stable" to "ALVR",
        "alvr.client.nightly" to "ALVR Nightly",
        // Immersed / Moonlight / Parsec VR streaming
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
        // Meta Quest Horizon OS shells & overlays
        "com.oculus.vrshell",
        "com.oculus.shellenv",
        "com.oculus.systemux",
        "com.oculus.systemdriver",
        "com.oculus.guardian",
        "com.oculus.ocms",
        "com.oculus.updater",
        "com.oculus.horizon",
        "com.oculus.os.settings",
        "com.meta.horizon.systemux",
        // PICO OS shells & overlays
        "com.pvr.launcher",
        "com.picovr.launcher",
        "com.picovr.home",
        "com.picovr.settings",
        "com.picovr.systemui",
        "com.picovr.boundary",
        "com.pvr.boundary",
        "com.pvr.settings",
        "com.bytedance.pico.launcher"
    )

    private val ignoredPrefixes: List<String> = listOf(
        "com.android.providers.",
        "com.android.internal.",
        "com.oculus.os.",
        "com.picovr.wing.",
        "com.pvr.service."
    )

    fun isStreamingPackage(packageName: String, customPackages: Set<String> = emptySet()): Boolean {
        if (builtInStreamingPackages.containsKey(packageName)) return true
        if (customPackages.any { it.equals(packageName, ignoreCase = true) }) return true
        val lower = packageName.lowercase()
        return lower.contains("virtualdesktop") ||
            lower.contains("steamlink") ||
            lower.contains("streamingassistant") ||
            lower.contains("xrstreamingclient") ||
            lower.startsWith("alvr.client")
    }

    fun streamingLabelFor(packageName: String, fallbackName: String): String {
        builtInStreamingPackages[packageName]?.let { return it }
        return fallbackName.ifBlank { packageName }
    }

    fun shouldIgnorePackage(packageName: String, customStreamingPackages: Set<String> = emptySet()): Boolean {
        if (packageName.isBlank()) return true
        // Streaming packages are ALWAYS tracked even if they live under com.oculus.* or com.picovr.*
        if (isStreamingPackage(packageName, customStreamingPackages)) return false
        if (ignoredExactPackages.contains(packageName)) return true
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
        val platform = detectCurrentPlatform()
        return when {
            model.isNotBlank() && platform == DevicePlatform.QUEST -> "Meta $model".replace("Meta Meta", "Meta")
            model.isNotBlank() && platform == DevicePlatform.PICO -> if (model.contains("PICO", ignoreCase = true)) model else "PICO $model"
            model.isNotBlank() -> model
            else -> "VR 头显"
        }
    }
}

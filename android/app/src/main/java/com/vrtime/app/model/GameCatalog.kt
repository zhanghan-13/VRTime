package com.vrtime.app.model

/**
 * Cross-platform VR game unification catalog (mirrors server `CROSS_PLATFORM_GAMES`).
 * Maps platform-specific package names & Steam AppIDs (Quest + PICO + PCVR) into one
 * canonical game identity so per-platform playtimes aggregate cleanly under a single game.
 */
object GameCatalog {

    data class ResolvedGame(
        val canonicalId: String,
        val displayName: String,
        val isCustomAlias: Boolean
    )

    private data class CatalogEntry(
        val canonicalId: String,
        val displayName: String,
        val packages: List<String>
    )

    private val catalogEntries: List<CatalogEntry> = listOf(
        CatalogEntry(
            "game:vrchat", "VRChat",
            listOf("com.vrchat.oculus.quest", "com.vrchat.pico", "com.vrchat.vrchat", "steam:438100", "vrchat.pcvr", "vrchat")
        ),
        CatalogEntry(
            "game:beat_saber", "Beat Saber",
            listOf("com.beatgames.beatsaber", "steam:620980")
        ),
        CatalogEntry(
            "game:eleven_table_tennis", "Eleven Table Tennis",
            listOf("quest.eleven.forfunlabs", "com.forfunlabs.eleven", "com.eleven.tabletennis", "steam:488310")
        ),
        CatalogEntry(
            "game:real_vr_fishing", "Real VR Fishing",
            listOf("com.devsunitedgames.realvrfishing", "com.devsunitedgames.realvrfishingp", "steam:1266470")
        ),
        CatalogEntry(
            "game:fruit_ninja_vr", "Fruit Ninja VR",
            listOf("com.halfbrick.fruitninjavr", "steam:486780")
        ),
        CatalogEntry(
            "game:fruit_ninja_vr_2", "Fruit Ninja VR 2",
            listOf("com.halfbrick.fruitninjavr2", "steam:1575520")
        ),
        CatalogEntry(
            "game:half_life_alyx", "Half-Life: Alyx",
            listOf("steam:546560")
        ),
        CatalogEntry(
            "game:arizona_sunshine_2", "Arizona Sunshine 2",
            listOf("com.vertigogames.arizonasunshine2", "steam:1540210")
        ),
        CatalogEntry(
            "game:red_matter_2", "Red Matter 2",
            listOf("com.verticalrobot.redmatter2", "steam:2081470", "steam:1286880")
        ),
        CatalogEntry(
            "game:skyrim_vr", "The Elder Scrolls V: Skyrim VR",
            listOf("steam:611670")
        ),
        CatalogEntry(
            "game:fallout_4_vr", "Fallout 4 VR",
            listOf("steam:611660")
        ),
        CatalogEntry(
            "game:no_mans_sky", "No Man's Sky",
            listOf("steam:275850")
        ),
        CatalogEntry(
            "game:subnautica", "Subnautica",
            listOf("steam:264710")
        ),
        CatalogEntry(
            "game:the_lab", "The Lab",
            listOf("steam:450390")
        ),
        CatalogEntry(
            "game:asgards_wrath_2", "Asgard's Wrath 2",
            listOf("com.sanzaru.wrath2")
        ),
        CatalogEntry(
            "game:ac_nexus_vr", "Assassin's Creed Nexus VR",
            listOf("com.ubisoft.acnexusvr")
        ),
        CatalogEntry(
            "game:batman_arkham_shadow", "Batman: Arkham Shadow",
            listOf("com.camouflaj.manta")
        ),
        CatalogEntry(
            "game:moss_2", "Moss: Book II",
            listOf("com.polyarc.moss2", "steam:2059670")
        ),
        CatalogEntry(
            "game:moss", "Moss",
            listOf("com.polyarc.moss", "steam:846470")
        ),
        CatalogEntry(
            "game:demeo", "Demeo",
            listOf("com.resolutiongames.demeo", "steam:1484280")
        ),
        CatalogEntry(
            "game:angry_birds_vr", "Angry Birds VR: Isle of Pigs",
            listOf("com.resolutiongames.abvriop", "com.resolutiongames.abvriop.demo", "steam:1001140")
        ),
        CatalogEntry(
            "game:bodycombat", "Les Mills Bodycombat",
            listOf("com.odders.shapeit", "com.odders.bodycombat")
        ),
        CatalogEntry(
            "game:the_wizards", "The Wizards",
            listOf("com.carbonstudio.thewizards", "steam:586950")
        ),
        CatalogEntry(
            "game:vacation_simulator", "Vacation Simulator",
            listOf("com.owlchemylabs.vacationsimulator", "steam:726830")
        ),
        CatalogEntry(
            "game:job_simulator", "Job Simulator",
            listOf("com.owlchemylabs.jobsimulator", "steam:448280")
        ),
        CatalogEntry(
            "game:superhot_vr", "SUPERHOT VR",
            listOf("com.superhot.superhotvr", "steam:617830")
        ),
        CatalogEntry(
            "game:pistol_whip", "Pistol Whip",
            listOf("com.cloudheadgames.pistolwhip", "steam:1079800")
        ),
        CatalogEntry(
            "game:rec_room", "Rec Room",
            listOf("com.againstgravity.recroom", "steam:471710")
        ),
        CatalogEntry(
            "game:pavlov_vr", "Pavlov VR",
            listOf("com.vankrupt.pavlov", "steam:555160")
        ),
        CatalogEntry(
            "game:walkabout_mini_golf", "Walkabout Mini Golf",
            listOf("com.mightycoconut.walkaboutminigolf", "steam:1408230")
        ),
        CatalogEntry(
            "game:bonelab", "BONELAB",
            listOf("com.stresslevelzero.bonelab", "steam:1592190")
        ),
        CatalogEntry(
            "game:blade_and_sorcery", "Blade & Sorcery",
            listOf("com.warpfrog.bladeandsorcery", "steam:629730")
        ),
        CatalogEntry(
            "game:i_am_cat", "I Am Cat",
            listOf("com.newfoldergames.iamcat", "steam:2934990")
        ),
        CatalogEntry(
            "game:youtube_vr", "YouTube VR",
            listOf("com.google.android.apps.youtube.vr.oculus", "com.google.android.apps.youtube.vr")
        ),
        // Unified streaming client variants
        CatalogEntry(
            "stream:virtual_desktop", "Virtual Desktop",
            listOf("virtualdesktop.android", "com.virtualdesktop.android", "com.guy.virtualdesktop")
        ),
        CatalogEntry(
            "stream:pico_connect", "PICO 互联",
            listOf("com.picovr.picostreamassistant", "com.picovr.streamingassistant", "com.pvr.streamingassistant", "com.pico.connect", "com.bytedance.pico.connect")
        ),
        CatalogEntry(
            "stream:steam_link", "Steam Link",
            listOf("com.valvesoftware.steamlinkvr", "com.valvesoftware.steamlink")
        ),
        CatalogEntry(
            "stream:meta_quest_link", "Meta Quest Link / Air Link",
            listOf("com.oculus.xrstreamingclient", "com.oculus.link")
        ),
        CatalogEntry(
            "stream:meta_remote_desktop", "Meta Remote Desktop",
            listOf("com.oculus.remotedesktop")
        ),
        CatalogEntry(
            "stream:alvr", "ALVR",
            listOf("alvr.client", "alvr.client.stable", "alvr.client.nightly")
        )
    )

    private val pkgToBuiltIn: Map<String, Pair<String, String>> = buildMap {
        for (entry in catalogEntries) {
            for (pkg in entry.packages) {
                put(pkg.lowercase(), entry.canonicalId to entry.displayName)
            }
        }
    }

    private val titleStripRegex = Regex("[\\s\\-_:：·•'\"()（）\\[\\]【】!！?？.,，]+")

    fun normalizeTitleKey(name: String): String =
        name.trim().lowercase().replace(titleStripRegex, "")

    fun resolve(
        packageName: String,
        appName: String,
        customAliases: Map<String, GameAlias> = emptyMap()
    ): ResolvedGame {
        val pkgLow = packageName.trim().lowercase()
        customAliases[pkgLow]?.let { alias ->
            return ResolvedGame(alias.canonicalId, alias.displayName, isCustomAlias = true)
        }
        pkgToBuiltIn[pkgLow]?.let { (cid, cname) ->
            return ResolvedGame(cid, cname, isCustomAlias = false)
        }
        return ResolvedGame(
            canonicalId = "pkg:$pkgLow",
            displayName = appName.trim().ifBlank { packageName },
            isCustomAlias = false
        )
    }
}

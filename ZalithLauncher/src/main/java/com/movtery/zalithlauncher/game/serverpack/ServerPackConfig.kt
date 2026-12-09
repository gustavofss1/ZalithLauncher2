/*
 * Zalith Launcher 2 — Forja & Núcleo Edition
 * Copyright (C) 2025-2026 MovTery <movtery228@qq.com> and contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/gpl-3.0.txt>.
 */

package com.movtery.zalithlauncher.game.serverpack

import com.movtery.zalithlauncher.path.DOWNLOAD_OKHTTP_CLIENT
import com.movtery.zalithlauncher.path.GLOBAL_JSON
import com.movtery.zalithlauncher.path.createRequestBuilder
import com.tencent.mmkv.MMKV
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.IOException

const val SERVER_PACK_CONFIG_URL = "https://gustavofss1.github.io/portal-servidor/config.json"
const val DEFAULT_GAME_VERSION = "1.21.1"
const val DEFAULT_NEOFORGE_VERSION = "21.1.268"
const val DEFAULT_VERSION_NAME = "Forja e Nucleo 1.21.1"
const val DEFAULT_SERVER_NAME = "Forja & Núcleo"

@Serializable
data class PortalConfig(
    @SerialName("site")
    val site: PortalSite = PortalSite(),
    @SerialName("worldPack")
    val worldPack: PortalWorldPack = PortalWorldPack(),
    @SerialName("server")
    val server: PortalServer = PortalServer(),
) {
    fun resolvedSiteName(): String = site.name.trim().ifEmpty { DEFAULT_SERVER_NAME }

    fun resolvedMobileUrl(): String =
        worldPack.mobileDownloadUrl.trim().ifEmpty { worldPack.downloadUrl.trim() }

    fun resolvedMobileSize(): String =
        worldPack.mobileFileSize.trim().ifEmpty {
            if (worldPack.mobileDownloadUrl.isBlank()) worldPack.fileSize.trim() else ""
        }

    fun resolvedPackVersion(): String = worldPack.version.trim()

    fun resolvedServerIp(): String = server.accessKey.trim()
}

@Serializable
data class PortalSite(
    @SerialName("name")
    val name: String = DEFAULT_SERVER_NAME,
)

@Serializable
data class PortalWorldPack(
    @SerialName("title")
    val title: String = "Pacote de Mundo",
    @SerialName("version")
    val version: String = "",
    @SerialName("mcVersion")
    val mcVersion: String = "Java $DEFAULT_GAME_VERSION",
    @SerialName("mobileDownloadUrl")
    val mobileDownloadUrl: String = "",
    @SerialName("mobileFileName")
    val mobileFileName: String = "",
    @SerialName("mobileFileSize")
    val mobileFileSize: String = "",
    @SerialName("downloadUrl")
    val downloadUrl: String = "",
    @SerialName("fileName")
    val fileName: String = "",
    @SerialName("fileSize")
    val fileSize: String = "",
)

@Serializable
data class PortalServer(
    @SerialName("accessKey")
    val accessKey: String = "",
)

@Serializable
data class PackManifest(
    @SerialName("minecraft")
    val minecraft: PackManifestMinecraft? = null,
    @SerialName("name")
    val name: String = "",
    @SerialName("version")
    val version: String = "",
    @SerialName("overrides")
    val overrides: String = "overrides",
) {
    fun resolvedMcVersion(): String =
        minecraft?.version?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_GAME_VERSION

    fun resolvedNeoForgeVersion(): String {
        val loaders = minecraft?.modLoaders.orEmpty()
        val match = loaders.firstOrNull { it.id.startsWith("neoforge-", ignoreCase = true) }
            ?: return DEFAULT_NEOFORGE_VERSION
        return match.id.substringAfter("-").trim().ifEmpty { DEFAULT_NEOFORGE_VERSION }
    }
}

@Serializable
data class PackManifestMinecraft(
    @SerialName("version")
    val version: String = DEFAULT_GAME_VERSION,
    @SerialName("modLoaders")
    val modLoaders: List<PackManifestLoader> = emptyList(),
)

@Serializable
data class PackManifestLoader(
    @SerialName("id")
    val id: String = "",
    @SerialName("primary")
    val primary: Boolean = false,
)

object ServerPackPrefs {
    private val mmkv: MMKV by lazy {
        MMKV.mmkvWithID("forja_server_pack", MMKV.MULTI_PROCESS_MODE)
    }

    var installedVersion: String
        get() = mmkv.decodeString("installed_version", "") ?: ""
        set(value) { mmkv.encode("installed_version", value) }

    var installedUrl: String
        get() = mmkv.decodeString("installed_url", "") ?: ""
        set(value) { mmkv.encode("installed_url", value) }

    var installedMcVersion: String
        get() = mmkv.decodeString("installed_mc_version", DEFAULT_GAME_VERSION) ?: DEFAULT_GAME_VERSION
        set(value) { mmkv.encode("installed_mc_version", value) }

    var installedNeoForgeVersion: String
        get() = mmkv.decodeString("installed_neoforge_version", "") ?: ""
        set(value) { mmkv.encode("installed_neoforge_version", value) }

    var installedVersionName: String
        get() = mmkv.decodeString("installed_version_name", DEFAULT_VERSION_NAME)
            ?.takeIf { it.isNotBlank() } ?: DEFAULT_VERSION_NAME
        set(value) { mmkv.encode("installed_version_name", value) }
}

suspend fun fetchPortalConfig(): PortalConfig = withContext(Dispatchers.IO) {
    val request = createRequestBuilder("$SERVER_PACK_CONFIG_URL?t=${System.currentTimeMillis()}")
        .header("Cache-Control", "no-cache")
        .get()
        .build()

    DOWNLOAD_OKHTTP_CLIENT.newCall(request).execute().use { response ->
        if (!response.isSuccessful) {
            throw IOException("Erro HTTP ${response.code} ao consultar pacote do servidor.")
        }
        val body = response.body.string()
        if (body.isBlank()) {
            throw IOException("Resposta vazia ao consultar config.json do servidor.")
        }
        GLOBAL_JSON.decodeFromString<PortalConfig>(body)
    }
}

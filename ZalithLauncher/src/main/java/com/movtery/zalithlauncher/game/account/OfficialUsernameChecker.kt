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

package com.movtery.zalithlauncher.game.account

import com.movtery.zalithlauncher.path.GLOBAL_JSON
import com.movtery.zalithlauncher.path.createOkHttpClientBuilder
import com.movtery.zalithlauncher.path.createRequestBuilder
import com.movtery.zalithlauncher.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private const val TAG = "OfficialUsernameChecker"

sealed interface OfficialUsernameCheckResult {
    data object Idle : OfficialUsernameCheckResult
    data object Checking : OfficialUsernameCheckResult
    data class Taken(val officialName: String, val uuid: String) : OfficialUsernameCheckResult
    data object Available : OfficialUsernameCheckResult
    data object Error : OfficialUsernameCheckResult
}

@Serializable
private data class MojangProfileResponse(
    @SerialName("id")
    val id: String = "",
    @SerialName("name")
    val name: String = "",
)

object OfficialUsernameChecker {
    private val validNameRegex = Regex("^[a-zA-Z0-9_]{1,16}$")
    private val cache = ConcurrentHashMap<String, OfficialUsernameCheckResult>()

    private val httpClient: OkHttpClient by lazy {
        createOkHttpClientBuilder { builder ->
            builder.connectTimeout(5, TimeUnit.SECONDS)
            builder.readTimeout(5, TimeUnit.SECONDS)
            builder.callTimeout(6, TimeUnit.SECONDS)
        }.build()
    }

    fun getCached(username: String): OfficialUsernameCheckResult? {
        val trimmed = username.trim()
        if (trimmed.isEmpty()) return OfficialUsernameCheckResult.Idle
        if (!validNameRegex.matches(trimmed)) return OfficialUsernameCheckResult.Available
        return cache[trimmed.lowercase()]
    }

    suspend fun check(username: String): OfficialUsernameCheckResult {
        val trimmed = username.trim()
        if (trimmed.isEmpty()) return OfficialUsernameCheckResult.Idle
        if (!validNameRegex.matches(trimmed)) return OfficialUsernameCheckResult.Available
        cache[trimmed.lowercase()]?.let { return it }

        return withContext(Dispatchers.IO) {
            val cacheKey = trimmed.lowercase()
            val primaryUrl = "https://api.minecraftservices.com/minecraft/profile/lookup/name/$trimmed"
            val fallbackUrl = "https://api.mojang.com/users/profiles/minecraft/$trimmed"

            try {
                queryEndpoint(primaryUrl, trimmed, cacheKey)?.let { return@withContext it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Logger.warning(TAG, "Primary Mojang lookup failed for $trimmed: ${e.message}")
            } catch (e: Exception) {
                Logger.warning(TAG, "Unexpected error during primary Mojang lookup for $trimmed", e)
            }

            try {
                queryEndpoint(fallbackUrl, trimmed, cacheKey)?.let { return@withContext it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.warning(TAG, "Fallback Mojang lookup failed for $trimmed", e)
            }

            OfficialUsernameCheckResult.Error
        }
    }

    /**
     * Queries a Mojang lookup URL. Returns null only when a 5xx server error occurs so the caller can try fallback.
     */
    private fun queryEndpoint(
        url: String,
        trimmedUsername: String,
        cacheKey: String,
    ): OfficialUsernameCheckResult? {
        val request = createRequestBuilder(url).get().build()
        httpClient.newCall(request).execute().use { response ->
            return when (response.code) {
                200 -> {
                    val body = response.body.string()
                    val profile = runCatching {
                        GLOBAL_JSON.decodeFromString<MojangProfileResponse>(body)
                    }.getOrNull()

                    val result = if (profile != null && profile.id.isNotBlank()) {
                        OfficialUsernameCheckResult.Taken(
                            officialName = profile.name.ifBlank { trimmedUsername },
                            uuid = profile.id,
                        )
                    } else {
                        OfficialUsernameCheckResult.Available
                    }
                    cache[cacheKey] = result
                    result
                }

                404, 204, 400 -> {
                    OfficialUsernameCheckResult.Available.also {
                        cache[cacheKey] = it
                    }
                }

                in 500..599 -> null
                else -> OfficialUsernameCheckResult.Error
            }
        }
    }
}

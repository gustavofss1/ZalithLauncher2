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

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import com.movtery.zalithlauncher.BuildConfig
import com.movtery.zalithlauncher.BuildKeys
import com.movtery.zalithlauncher.R
import com.movtery.zalithlauncher.coroutine.Task
import com.movtery.zalithlauncher.coroutine.TaskFlowExecutor
import com.movtery.zalithlauncher.coroutine.TitledTask
import com.movtery.zalithlauncher.coroutine.addTask
import com.movtery.zalithlauncher.coroutine.buildPhase
import com.movtery.zalithlauncher.path.DOWNLOAD_OKHTTP_CLIENT
import com.movtery.zalithlauncher.path.GLOBAL_JSON
import com.movtery.zalithlauncher.path.PathManager
import com.movtery.zalithlauncher.path.createRequestBuilder
import com.movtery.zalithlauncher.ui.androidText
import com.movtery.zalithlauncher.utils.file.formatFileSize
import com.movtery.zalithlauncher.utils.logging.Logger
import com.movtery.zalithlauncher.utils.network.withSpeedReport
import com.movtery.zalithlauncher.utils.string.getMessageOrToString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.apache.commons.io.FileUtils
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

private const val TAG = "AppSelfUpdater"
private const val GITHUB_RELEASE_API_URL =
    "https://api.github.com/repos/gustavofss1/ZalithLauncher2/releases/tags/latest"
private const val FALLBACK_UNIVERSAL_APK_URL =
    "https://github.com/gustavofss1/ZalithLauncher2/releases/download/latest/ZalithLauncher-2.9.2.apk"
private const val FALLBACK_ARM64_APK_URL =
    "https://github.com/gustavofss1/ZalithLauncher2/releases/download/latest/ZalithLauncher-2.9.2-arm64-v8a.apk"
private val APK_DOWNLOAD_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(20L)
private val BUILD_TIME_TOLERANCE_MS = TimeUnit.MINUTES.toMillis(15L)
private val RELEASE_BUILD_CODE_REGEX = Regex("""Build:\s*(\d+)""")

@Serializable
private data class GitHubReleaseResponse(
    @SerialName("body")
    val body: String = "",
    @SerialName("assets")
    val assets: List<GitHubReleaseAsset> = emptyList(),
)

@Serializable
private data class GitHubReleaseAsset(
    @SerialName("name")
    val name: String = "",
    @SerialName("size")
    val size: Long = 0L,
    @SerialName("updated_at")
    val updatedAt: String = "",
    @SerialName("browser_download_url")
    val downloadUrl: String = "",
)

private data class LatestReleaseInfo(
    val asset: GitHubReleaseAsset,
    val remoteVersionCode: Int?,
    val isNewer: Boolean,
)

data class AppUpdateUiState(
    val isChecking: Boolean = false,
    val isDownloading: Boolean = false,
    val hasUpdate: Boolean = false,
    val latestApkUrl: String = "",
    val latestApkName: String = "",
    val latestApkSize: Long = 0L,
)

/**
 * Autoatualizador do próprio APK conectado direto à Release do GitHub (gustavofss1/ZalithLauncher2).
 */
object AppSelfUpdater {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _uiState = MutableStateFlow(AppUpdateUiState())
    val uiState: StateFlow<AppUpdateUiState> = _uiState.asStateFlow()

    private val _activeTasks = MutableStateFlow<List<TitledTask>>(emptyList())
    val activeTasks: StateFlow<List<TitledTask>> = _activeTasks.asStateFlow()

    private val _errorDialog = MutableStateFlow<String?>(null)
    val errorDialog: StateFlow<String?> = _errorDialog.asStateFlow()

    @Volatile
    private var activeExecutor: TaskFlowExecutor? = null
    @Volatile
    private var checkedOnce = false

    private fun buildTimeMillis(): Long = BuildKeys.BUILD_TIME_MS.toLongOrNull() ?: 0L

    private fun defaultFallbackUrl(): String =
        if (BuildKeys.BUILD_ARCH == "arm64") FALLBACK_ARM64_APK_URL else FALLBACK_UNIVERSAL_APK_URL

    private fun selectMatchingAsset(assets: List<GitHubReleaseAsset>): GitHubReleaseAsset? {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) && it.downloadUrl.isNotBlank() }
        if (apks.isEmpty()) return null
        return if (BuildKeys.BUILD_ARCH == "arm64") {
            apks.firstOrNull { it.name.contains("arm64-v8a", ignoreCase = true) }
                ?: apks.firstOrNull { !it.name.contains("-arm", ignoreCase = true) && !it.name.contains("-x86", ignoreCase = true) }
                ?: apks.first()
        } else {
            apks.firstOrNull {
                !it.name.contains("arm64", ignoreCase = true) &&
                    !it.name.contains("armeabi", ignoreCase = true) &&
                    !it.name.contains("x86", ignoreCase = true)
            } ?: apks.first()
        }
    }

    private suspend fun fetchLatestReleaseInfo(): LatestReleaseInfo? = withContext(Dispatchers.IO) {
        val request = createRequestBuilder("$GITHUB_RELEASE_API_URL?t=${System.currentTimeMillis()}")
            .header("Accept", "application/vnd.github+json")
            .header("Cache-Control", "no-cache")
            .get()
            .build()

        DOWNLOAD_OKHTTP_CLIENT.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Erro HTTP ${response.code} ao consultar atualizações do app.")
            }
            val body = response.body.string()
            if (body.isBlank()) return@withContext null
            val release = GLOBAL_JSON.decodeFromString<GitHubReleaseResponse>(body)
            val asset = selectMatchingAsset(release.assets) ?: return@withContext null
            val remoteVersionCode = RELEASE_BUILD_CODE_REGEX
                .find(release.body)
                ?.groupValues
                ?.getOrNull(1)
                ?.toIntOrNull()

            val isNewer = if (remoteVersionCode != null) {
                remoteVersionCode > BuildConfig.VERSION_CODE
            } else {
                val remoteMillis = runCatching { Instant.parse(asset.updatedAt).toEpochMilli() }.getOrDefault(0L)
                val localBuildMs = buildTimeMillis()
                localBuildMs > 0L && remoteMillis > localBuildMs + BUILD_TIME_TOLERANCE_MS
            }

            LatestReleaseInfo(
                asset = asset,
                remoteVersionCode = remoteVersionCode,
                isNewer = isNewer,
            )
        }
    }

    fun checkForUpdateSilently() {
        if (checkedOnce || activeExecutor != null) return
        checkedOnce = true

        scope.launch {
            _uiState.update { it.copy(isChecking = true) }
            try {
                val info = fetchLatestReleaseInfo()
                if (info != null) {
                    _uiState.update {
                        it.copy(
                            isChecking = false,
                            hasUpdate = info.isNewer,
                            latestApkUrl = info.asset.downloadUrl,
                            latestApkName = info.asset.name,
                            latestApkSize = info.asset.size,
                        )
                    }
                } else {
                    _uiState.update { it.copy(isChecking = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.warning(TAG, "Falha silenciosa ao verificar atualização do app.", e)
                _uiState.update { it.copy(isChecking = false) }
            }
        }
    }

    fun startSelfUpdate(context: Context) {
        if (activeExecutor != null || _uiState.value.isChecking) return
        val appContext = context.applicationContext
        _errorDialog.value = null

        scope.launch {
            _uiState.update { it.copy(isChecking = true) }
            val info = try {
                fetchLatestReleaseInfo()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.warning(TAG, "Falha ao verificar atualização do app.", e)
                _uiState.update { it.copy(isChecking = false) }
                _errorDialog.value = e.message?.takeIf { it.isNotBlank() } ?: e.getMessageOrToString()
                return@launch
            }

            if (info == null) {
                _uiState.update { it.copy(isChecking = false) }
                _errorDialog.value = "Nenhuma versão do aplicativo foi encontrada no servidor."
                return@launch
            }

            _uiState.update {
                it.copy(
                    isChecking = false,
                    hasUpdate = info.isNewer,
                    latestApkUrl = info.asset.downloadUrl,
                    latestApkName = info.asset.name,
                    latestApkSize = info.asset.size,
                )
            }

            if (!info.isNewer) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        appContext,
                        "O app já está na versão mais recente!",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                return@launch
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !appContext.packageManager.canRequestPackageInstalls()) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        appContext,
                        "Ative 'Permitir desta fonte' para instalar a atualização e toque em Atualizar app novamente.",
                        Toast.LENGTH_LONG
                    ).show()
                    runCatching {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${appContext.packageName}")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        appContext.startActivity(intent)
                    }
                }
                return@launch
            }

            val downloadUrl = info.asset.downloadUrl.ifBlank { defaultFallbackUrl() }
            beginApkDownload(appContext, downloadUrl)
        }
    }

    private fun beginApkDownload(
        appContext: Context,
        downloadUrl: String,
    ) {
        if (activeExecutor != null) return
        val executor = TaskFlowExecutor(scope)
        activeExecutor = executor
        _uiState.update { it.copy(isDownloading = true) }

        val collectJob = scope.launch {
            executor.tasksFlow.collect { tasks ->
                _activeTasks.value = tasks
            }
        }

        val apkDir = File(PathManager.DIR_CACHE, "app_update")
        val apkFile = File(apkDir, "ZalithLauncher-update.apk")

        executor.executePhasesAsync(
            onStart = {
                executor.addPhase(
                    buildPhase {
                        addTask(
                            id = "AppSelfUpdate.Download",
                            title = androidText("Baixando atualização do app"),
                            icon = R.drawable.ic_download,
                            dispatcher = Dispatchers.IO,
                        ) { task ->
                            task.updateProgress(-1f)
                            task.updateMessage(androidText("Preparando download…"))

                            FileUtils.deleteQuietly(apkDir)
                            apkDir.mkdirs()

                            downloadApkFile(url = downloadUrl, outputFile = apkFile, task = task)
                        }
                    }
                )
            },
            onComplete = {
                collectJob.cancel()
                activeExecutor = null
                _activeTasks.value = emptyList()
                _uiState.update { it.copy(isDownloading = false, hasUpdate = false) }
                scope.launch(Dispatchers.Main) {
                    launchApkInstaller(appContext, apkFile)
                }
            },
            onCancel = {
                collectJob.cancel()
                activeExecutor = null
                _activeTasks.value = emptyList()
                _uiState.update { it.copy(isDownloading = false) }
                FileUtils.deleteQuietly(apkDir)
            },
            onError = { err ->
                collectJob.cancel()
                activeExecutor = null
                _activeTasks.value = emptyList()
                _uiState.update { it.copy(isDownloading = false) }
                FileUtils.deleteQuietly(apkDir)
                _errorDialog.value = err.message?.takeIf { it.isNotBlank() } ?: err.getMessageOrToString()
            }
        )
    }

    fun cancelUpdate() {
        activeExecutor?.cancel()
        activeExecutor = null
        _activeTasks.value = emptyList()
        _uiState.update { it.copy(isDownloading = false) }
    }

    fun dismissError() {
        _errorDialog.value = null
    }

    private suspend fun downloadApkFile(
        url: String,
        outputFile: File,
        task: Task,
    ) = withTimeout(APK_DOWNLOAD_TIMEOUT_MS) {
        val downloadClient = DOWNLOAD_OKHTTP_CLIENT.newBuilder()
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        val request = createRequestBuilder(url).get().build()
        val call = downloadClient.newCall(request)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Erro HTTP ${response.code} ao baixar o APK.")
                }
                val body = response.body
                val totalBytes = body.contentLength()
                var downloaded = 0L

                withSpeedReport(
                    onSpeedReport = { bytesPerSec -> task.updateSpeed(bytesPerSec) },
                    onClear = { task.clearSpeed() }
                ) { reportBytes ->
                    body.byteStream().use { input ->
                        FileOutputStream(outputFile).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var lastUpdate = 0L
                            while (true) {
                                coroutineContext.ensureActive()
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloaded += read
                                reportBytes(read.toLong())

                                if (totalBytes > 0L) {
                                    task.updateProgress((downloaded.toDouble() / totalBytes.toDouble()).toFloat())
                                } else {
                                    task.updateProgress(-1f)
                                }

                                val now = System.currentTimeMillis()
                                if (now - lastUpdate >= 250L) {
                                    lastUpdate = now
                                    val msg = if (totalBytes > 0L) {
                                        "${formatFileSize(downloaded)} / ${formatFileSize(totalBytes)}"
                                    } else {
                                        formatFileSize(downloaded)
                                    }
                                    task.updateMessage(androidText(msg))
                                }
                            }
                            output.flush()
                        }
                    }
                }

                if (totalBytes > 0L && downloaded < totalBytes) {
                    throw IOException("Download incompleto (${formatFileSize(downloaded)} de ${formatFileSize(totalBytes)}).")
                }
                task.updateProgress(1f)
            }
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        }
    }

    private fun launchApkInstaller(context: Context, apkFile: File) {
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.provider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        } catch (e: Throwable) {
            Logger.error(TAG, "Erro ao abrir instalador do APK.", e)
            _errorDialog.value = "Não foi possível abrir o instalador do Android: ${e.message}"
        }
    }
}

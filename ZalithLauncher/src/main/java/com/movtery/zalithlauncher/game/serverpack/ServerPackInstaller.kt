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
import com.movtery.zalithlauncher.R
import com.movtery.zalithlauncher.coroutine.Task
import com.movtery.zalithlauncher.coroutine.TaskFlowExecutor
import com.movtery.zalithlauncher.coroutine.TaskLogOutput
import com.movtery.zalithlauncher.coroutine.TitledTask
import com.movtery.zalithlauncher.coroutine.addTask
import com.movtery.zalithlauncher.coroutine.buildPhase
import com.movtery.zalithlauncher.game.addons.modloader.ModLoader
import com.movtery.zalithlauncher.game.addons.modloader.forgelike.neoforge.NeoForgeVersion
import com.movtery.zalithlauncher.game.addons.modloader.forgelike.neoforge.NeoForgeVersions
import com.movtery.zalithlauncher.game.download.game.GameDownloadInfo
import com.movtery.zalithlauncher.game.download.game.GameInstaller
import com.movtery.zalithlauncher.game.path.GamePathManager
import com.movtery.zalithlauncher.game.path.getGameHome
import com.movtery.zalithlauncher.game.path.getVersionsHome
import com.movtery.zalithlauncher.game.version.installed.SettingState
import com.movtery.zalithlauncher.game.version.installed.VersionConfig
import com.movtery.zalithlauncher.game.version.installed.VersionsManager
import com.movtery.zalithlauncher.game.version.installed.getZalithVersionPath
import com.movtery.zalithlauncher.game.version.multiplayer.AllServers
import com.movtery.zalithlauncher.game.version.multiplayer.ServerData
import com.movtery.zalithlauncher.path.DOWNLOAD_OKHTTP_CLIENT
import com.movtery.zalithlauncher.path.GLOBAL_JSON
import com.movtery.zalithlauncher.path.PathManager
import com.movtery.zalithlauncher.path.createRequestBuilder
import com.movtery.zalithlauncher.ui.androidText
import com.movtery.zalithlauncher.utils.file.copyDirectoryContents
import com.movtery.zalithlauncher.utils.file.extractFromZip
import com.movtery.zalithlauncher.utils.file.formatFileSize
import com.movtery.zalithlauncher.utils.logging.Logger
import com.movtery.zalithlauncher.utils.network.withSpeedReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.apache.commons.compress.archivers.zip.ZipFile as ApacheZipFile
import org.apache.commons.io.FileUtils
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile as JDKZipFile
import kotlin.coroutines.coroutineContext

private const val TAG = "ServerPackInstaller"
private val PACK_DOWNLOAD_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(20L)

/**
 * Baixa e instala automaticamente o pacote de celular do servidor,
 * configurando Minecraft 1.21.1 + NeoForge por padrão sem precisar fechar o app.
 */
class ServerPackInstaller(
    private val context: Context,
    private val scope: CoroutineScope,
    private val initialConfig: PortalConfig? = null,
) {
    private val taskExecutor = TaskFlowExecutor(scope)
    val tasksFlow: StateFlow<List<TitledTask>> = taskExecutor.tasksFlow

    private val _logOutput = MutableStateFlow<TaskLogOutput?>(null)
    val logOutput: StateFlow<TaskLogOutput?> = _logOutput.asStateFlow()

    private val tempRootDir: File
        get() = File(PathManager.DIR_CACHE, "temp_server_pack")

    @Volatile
    private var resolvedConfig: PortalConfig? = initialConfig
    @Volatile
    private var resolvedMcVersion: String = DEFAULT_GAME_VERSION
    @Volatile
    private var resolvedNeoForgeVersion: String = DEFAULT_NEOFORGE_VERSION
    @Volatile
    private var extractedOverridesDir: File? = null

    fun start(
        onFinished: (versionName: String, config: PortalConfig) -> Unit,
        onCancelled: () -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        if (taskExecutor.isRunning()) return

        val versionName = ServerPackPrefs.installedVersionName
        taskExecutor.executePhasesAsync(
            onStart = {
                taskExecutor.addPhases(buildInitialPhases(versionName))
            },
            onComplete = {
                val cfg = resolvedConfig ?: PortalConfig()
                onFinished(versionName, cfg)
            },
            onCancel = {
                cleanupTempDirQuietly()
                onCancelled()
            },
            onError = { err ->
                cleanupTempDirQuietly()
                onError(err)
            }
        )
    }

    fun cancel() {
        taskExecutor.cancel()
        cleanupTempDirQuietly()
    }

    private fun buildInitialPhases(versionName: String): List<TaskFlowExecutor.TaskPhase> {
        val zipFile = File(tempRootDir, "server_pack.zip")
        val unpackDir = File(tempRootDir, "unpacked")

        return listOf(
            buildPhase {
                // 1. Consulta config.json do portal
                addTask(
                    id = "ServerPack.FetchConfig",
                    title = androidText("Consultando pacote do servidor"),
                    icon = R.drawable.ic_refresh,
                    dispatcher = Dispatchers.IO,
                ) { task ->
                    task.updateProgress(-1f)
                    GamePathManager.waitForRefresh()
                    VersionsManager.waitForRefresh()

                    val cfg = fetchPortalConfig()
                    val url = cfg.resolvedMobileUrl()
                    if (url.isBlank()) {
                        throw IOException("Link do pacote de celular ainda não está configurado no site.")
                    }
                    resolvedConfig = cfg
                    val verLabel = cfg.resolvedPackVersion().takeIf { it.isNotEmpty() }?.let { "v$it" } ?: "mais recente"
                    task.updateMessage(androidText("Pacote $verLabel encontrado"))
                }

                // 2. Baixa o ZIP do pacote de celular com barra de progresso e velocidade
                addTask(
                    id = "ServerPack.DownloadZip",
                    title = androidText("Baixando pacote de celular"),
                    icon = R.drawable.ic_download,
                    dispatcher = Dispatchers.IO,
                ) { task ->
                    val cfg = resolvedConfig ?: throw IOException("Configuração do pacote indisponível.")
                    val downloadUrl = cfg.resolvedMobileUrl()

                    cleanupTempDirQuietly()
                    tempRootDir.mkdirs()
                    unpackDir.mkdirs()

                    downloadPackZip(
                        url = downloadUrl,
                        outputFile = zipFile,
                        task = task,
                    )
                }

                // 3. Extrai o ZIP, lê manifest.json e decide instalar ou atualizar NeoForge 1.21.1
                addTask(
                    id = "ServerPack.ExtractAndPrepare",
                    title = androidText("Preparando NeoForge $DEFAULT_GAME_VERSION e arquivos"),
                    icon = R.drawable.ic_unarchive_outlined,
                    dispatcher = Dispatchers.IO,
                ) { task ->
                    task.updateProgress(-1f)
                    task.updateMessage(androidText("Extraindo arquivos do pacote…"))

                    extractZipSafely(zipFile, unpackDir)
                    val packRoot = resolvePackRoot(unpackDir)
                    val manifest = readPackManifest(packRoot)

                    val mcVer = manifest?.resolvedMcVersion() ?: DEFAULT_GAME_VERSION
                    val nfVer = manifest?.resolvedNeoForgeVersion() ?: DEFAULT_NEOFORGE_VERSION
                    resolvedMcVersion = mcVer
                    resolvedNeoForgeVersion = nfVer
                    extractedOverridesDir = resolveOverridesDir(packRoot, manifest)

                    val targetClientDir = File(getVersionsHome(), versionName)
                    val versionJson = File(targetClientDir, "$versionName.json")

                    if (!versionJson.exists()) {
                        // Primeira instalação: instala Minecraft 1.21.1 + NeoForge automaticamente
                        task.updateMessage(androidText("Preparando instalação do NeoForge $nfVer…"))
                        val neoForge = resolveNeoForgeVersion(mcVer, nfVer)
                        val gameInstaller = GameInstaller(
                            context = context,
                            info = GameDownloadInfo(
                                gameVersion = mcVer,
                                customVersionName = versionName,
                                neoforge = neoForge,
                            ),
                            scope = scope,
                            logOutputHolder = _logOutput,
                        )
                        taskExecutor.addPhases(
                            gameInstaller.getTaskPhase(
                                createIsolation = false,
                                onInstalled = { installedDir ->
                                    taskExecutor.addPhase(buildApplyPackPhase(versionName, installedDir))
                                }
                            )
                        )
                    } else {
                        // Já instalado: verifica se o Minecraft/NeoForge mudou; se não mudou, só atualiza os mods!
                        val existing = VersionsManager.loadVersion(getGameHome(), versionName)
                        val existingMc = existing?.getVersionInfo()?.minecraftVersion
                        val existingNf = existing?.getVersionInfo()?.getLoader(ModLoader.NEOFORGE)?.version

                        val loaderMatches = existing != null &&
                            existing.isValid() &&
                            existingMc == mcVer &&
                            (existingNf == nfVer || existingNf?.endsWith(nfVer) == true)

                        if (loaderMatches) {
                            Logger.info(TAG, "Minecraft $mcVer + NeoForge $nfVer já instalado; aplicando atualização rápida.")
                            taskExecutor.addPhase(buildApplyPackPhase(versionName, targetClientDir))
                        } else {
                            Logger.info(TAG, "Atualizando loader de ($existingMc / $existingNf) para ($mcVer / NeoForge $nfVer).")
                            task.updateMessage(androidText("Atualizando NeoForge para $nfVer…"))
                            val neoForge = resolveNeoForgeVersion(mcVer, nfVer)
                            val gameInstaller = GameInstaller(
                                context = context,
                                info = GameDownloadInfo(
                                    gameVersion = mcVer,
                                    customVersionName = versionName,
                                    neoforge = neoForge,
                                ),
                                scope = scope,
                                logOutputHolder = _logOutput,
                            )
                            taskExecutor.addPhases(
                                gameInstaller.getModifyTaskPhase(
                                    onModified = { modifiedDir ->
                                        taskExecutor.addPhase(buildApplyPackPhase(versionName, modifiedDir))
                                    }
                                )
                            )
                        }
                    }
                }
            }
        )
    }

    private fun buildApplyPackPhase(
        versionName: String,
        targetClientDir: File,
    ): TaskFlowExecutor.TaskPhase = buildPhase {
        addTask(
            id = "ServerPack.ApplyFiles",
            title = androidText("Aplicando mods e configurações"),
            icon = R.drawable.ic_build_outlined,
            dispatcher = Dispatchers.IO,
        ) { task ->
            task.updateProgress(-1f)
            targetClientDir.mkdirs()

            val cfg = resolvedConfig ?: PortalConfig()
            val overridesDir = extractedOverridesDir
            if (overridesDir != null && overridesDir.isDirectory) {
                // 1. Atualiza a pasta mods limpando os .jar antigos para evitar conflito de mods duplicados
                val sourceModsDir = File(overridesDir, "mods")
                if (sourceModsDir.isDirectory) {
                    task.updateMessage(androidText("Atualizando mods…"))
                    val targetModsDir = File(targetClientDir, "mods")
                    targetModsDir.mkdirs()
                    targetModsDir.listFiles()?.forEach { file ->
                        val lower = file.name.lowercase()
                        if (file.isFile && (lower.endsWith(".jar") || lower.endsWith(".jar.disabled"))) {
                            FileUtils.deleteQuietly(file)
                        }
                    }
                    copyDirectoryContents(sourceModsDir, targetModsDir) { progress ->
                        task.updateProgress(progress * 0.65f)
                    }
                }

                // 2. Copia config e demais pastas de overrides preservando saves/options/screenshots do jogador
                task.updateMessage(androidText("Aplicando configurações…"))
                val otherEntries = overridesDir.listFiles()?.filter {
                    !it.name.equals("mods", ignoreCase = true) &&
                        !it.name.equals("manifest.json", ignoreCase = true) &&
                        !it.name.equals("__MACOSX", ignoreCase = true)
                }.orEmpty()

                otherEntries.forEachIndexed { idx, entry ->
                    ensureActive()
                    val dest = File(targetClientDir, entry.name)
                    if (entry.isDirectory) {
                        dest.mkdirs()
                        copyDirectoryContents(entry, dest)
                    } else if (entry.isFile) {
                        dest.parentFile?.mkdirs()
                        entry.copyTo(dest, overwrite = true)
                    }
                    if (otherEntries.isNotEmpty()) {
                        task.updateProgress(0.65f + 0.25f * ((idx + 1).toFloat() / otherEntries.size.toFloat()))
                    }
                }
            }

            // 3. Configura isolamento da versão (preserva configurações de RAM/renderizador se já existirem)
            task.updateProgress(0.92f)
            task.updateMessage(androidText("Configurando versão NeoForge $resolvedMcVersion…"))

            val configFile = File(getZalithVersionPath(targetClientDir), "version.config")
            val versionConfig = if (configFile.exists()) {
                VersionConfig.parseConfig(targetClientDir)
            } else {
                VersionConfig.createIsolationForModPack(targetClientDir)
            }
            val packVer = cfg.resolvedPackVersion()
            versionConfig.isolationType = SettingState.ENABLE
            versionConfig.versionSummary = if (packVer.isNotEmpty()) {
                "NeoForge $resolvedMcVersion • Pacote v$packVer"
            } else {
                "NeoForge $resolvedMcVersion"
            }
            versionConfig.save()

            // 4. Garante o servidor cadastrado em servers.dat
            val serverIp = cfg.resolvedServerIp()
            if (serverIp.isNotEmpty()) {
                ensureServerEntry(
                    gameDir = targetClientDir,
                    serverName = cfg.resolvedSiteName(),
                    serverIp = serverIp,
                )
            }

            // 5. Salva metadados do pacote instalado
            ServerPackPrefs.installedVersion = packVer
            ServerPackPrefs.installedUrl = cfg.resolvedMobileUrl()
            ServerPackPrefs.installedMcVersion = resolvedMcVersion
            ServerPackPrefs.installedNeoForgeVersion = resolvedNeoForgeVersion
            ServerPackPrefs.installedVersionName = versionName

            // 6. Limpa cache e atualiza a lista de versões ao vivo sem fechar o app
            task.updateProgress(0.98f)
            task.updateMessage(androidText("Finalizando…"))
            cleanupTempDirQuietly()

            VersionsManager.refresh("[ServerPack] Applied", trySetVersion = versionName)
            VersionsManager.waitForRefresh()
            task.updateProgress(1f)
        }
    }

    private suspend fun downloadPackZip(
        url: String,
        outputFile: File,
        task: Task,
    ) = withTimeout(PACK_DOWNLOAD_TIMEOUT_MS) {
        var lastError: Throwable? = null
        val downloadClient = DOWNLOAD_OKHTTP_CLIENT.newBuilder()
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        for (attempt in 1..2) {
            coroutineContext.ensureActive()
            try {
                val request = createRequestBuilder(url).get().build()
                val call = downloadClient.newCall(request)
                try {
                    call.execute().use { response ->
                        if (!response.isSuccessful) {
                            throw IOException("Erro HTTP ${response.code} ao baixar o pacote.")
                        }
                        val body = response.body
                        val totalBytes = body.contentLength()
                        var downloaded = 0L

                        outputFile.parentFile?.mkdirs()
                        withSpeedReport(
                            onSpeedReport = { bytesPerSec -> task.updateSpeed(bytesPerSec) },
                            onClear = { task.clearSpeed() }
                        ) { reportBytes ->
                            body.byteStream().use { input ->
                                FileOutputStream(outputFile).use { output ->
                                    val buffer = ByteArray(64 * 1024)
                                    var lastMessageUpdate = 0L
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
                                        if (now - lastMessageUpdate >= 250L) {
                                            lastMessageUpdate = now
                                            val progressText = if (totalBytes > 0L) {
                                                "${formatFileSize(downloaded)} / ${formatFileSize(totalBytes)}"
                                            } else {
                                                formatFileSize(downloaded)
                                            }
                                            task.updateMessage(androidText(progressText))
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
                        return@withTimeout
                    }
                } catch (e: CancellationException) {
                    call.cancel()
                    throw e
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                Logger.warning(TAG, "Tentativa $attempt de download falhou: ${e.message}", e)
                FileUtils.deleteQuietly(outputFile)
                if (attempt < 2) {
                    delay(1200L)
                }
            }
        }
        throw lastError ?: IOException("Falha ao baixar o pacote de celular.")
    }

    private suspend fun extractZipSafely(zipFile: File, outputDir: File) {
        try {
            JDKZipFile(zipFile).use { zip ->
                zip.extractFromZip("", outputDir)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Logger.warning(TAG, "JDK ZipFile falhou; usando Apache ZipFile.", e)
            ApacheZipFile.builder().setFile(zipFile).get().use { zip ->
                zip.extractFromZip("", outputDir)
            }
        }
    }

    private fun resolvePackRoot(unpackDir: File): File {
        if (File(unpackDir, "manifest.json").isFile ||
            File(unpackDir, "overrides").isDirectory ||
            File(unpackDir, "mods").isDirectory
        ) {
            return unpackDir
        }

        val meaningfulEntries = unpackDir.listFiles()?.filter {
            it.name != "__MACOSX" && !it.name.startsWith(".")
        }.orEmpty()

        if (meaningfulEntries.size == 1 && meaningfulEntries[0].isDirectory) {
            return meaningfulEntries[0]
        }
        return unpackDir
    }

    private fun readPackManifest(packRoot: File): PackManifest? {
        val manifestFile = File(packRoot, "manifest.json")
        if (!manifestFile.isFile) return null
        return runCatching {
            GLOBAL_JSON.decodeFromString<PackManifest>(manifestFile.readText())
        }.onFailure {
            Logger.warning(TAG, "Não foi possível ler manifest.json, usando NeoForge $DEFAULT_GAME_VERSION padrão.", it)
        }.getOrNull()
    }

    private fun resolveOverridesDir(packRoot: File, manifest: PackManifest?): File {
        val overridesName = manifest?.overrides?.trim()?.takeIf { it.isNotEmpty() } ?: "overrides"
        val candidate = File(packRoot, overridesName)
        if (candidate.isDirectory) return candidate
        val defaultOverrides = File(packRoot, "overrides")
        if (defaultOverrides.isDirectory) return defaultOverrides
        return packRoot
    }

    private suspend fun resolveNeoForgeVersion(
        mcVersion: String,
        preferredVersion: String,
    ): NeoForgeVersion {
        val fetched = runCatching {
            NeoForgeVersions.fetchNeoForgeList(force = false, gameVersion = mcVersion)
        }.onFailure {
            Logger.warning(TAG, "Falha ao listar versões do NeoForge; usando $preferredVersion direto.", it)
        }.getOrNull()

        return fetched?.firstOrNull { it.versionName == preferredVersion }
            ?: fetched?.firstOrNull { !it.isBeta }
            ?: fetched?.firstOrNull()
            ?: NeoForgeVersion(preferredVersion, isLegacyForge = false)
    }

    private suspend fun ensureServerEntry(
        gameDir: File,
        serverName: String,
        serverIp: String,
    ) {
        runCatching {
            val serversFile = File(gameDir, "servers.dat")
            val allServers = AllServers()
            allServers.loadServers(serversFile)
            val alreadyExists = allServers.serverList.any {
                it.originIp.trim().equals(serverIp.trim(), ignoreCase = true)
            }
            if (!alreadyExists) {
                allServers.addServer(
                    ServerData(
                        name = serverName,
                        originIp = serverIp,
                    )
                )
                allServers.save(gameDir)
            }
        }.onFailure {
            Logger.warning(TAG, "Não foi possível atualizar servers.dat automaticamente.", it)
        }
    }

    private fun cleanupTempDirQuietly() {
        runCatching {
            val dir = tempRootDir
            if (dir.exists()) FileUtils.deleteQuietly(dir)
        }
    }
}

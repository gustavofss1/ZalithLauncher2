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
import android.widget.Toast
import com.movtery.zalithlauncher.game.path.GamePathManager
import com.movtery.zalithlauncher.game.version.installed.VersionsManager
import com.movtery.zalithlauncher.utils.logging.Logger
import com.movtery.zalithlauncher.utils.string.getMessageOrToString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "ServerPackManager"

data class ServerPackUiState(
    val isChecking: Boolean = false,
    val isInstalling: Boolean = false,
    val isInstalled: Boolean = false,
    val siteName: String = DEFAULT_SERVER_NAME,
    val installedVersion: String = "",
    val remoteVersion: String = "",
    val remoteSize: String = "",
    val mcVersion: String = DEFAULT_GAME_VERSION,
    val hasUpdate: Boolean = false,
    val lastError: String? = null,
)

/**
 * Gerencia a verificação automática e atualização sob demanda do pacote do servidor.
 */
object ServerPackManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _uiState = MutableStateFlow(ServerPackUiState())
    val uiState: StateFlow<ServerPackUiState> = _uiState.asStateFlow()

    private val _activeInstaller = MutableStateFlow<ServerPackInstaller?>(null)
    val activeInstaller: StateFlow<ServerPackInstaller?> = _activeInstaller.asStateFlow()

    private val _errorDialog = MutableStateFlow<String?>(null)
    val errorDialog: StateFlow<String?> = _errorDialog.asStateFlow()

    @Volatile
    private var autoSyncTriggeredForSession = false
    @Volatile
    private var cachedPortalConfig: PortalConfig? = null

    init {
        scope.launch {
            VersionsManager.versions.collect {
                refreshLocalInstalledStatus()
            }
        }
    }

    private fun isManagedVersionPresent(): Boolean {
        val versionName = ServerPackPrefs.installedVersionName
        return VersionsManager.isVersionExists(versionName, checkJson = true)
    }

    private fun refreshLocalInstalledStatus() {
        val present = isManagedVersionPresent()
        val installedVer = if (present) ServerPackPrefs.installedVersion else ""
        val installedUrl = if (present) ServerPackPrefs.installedUrl else ""
        val remote = cachedPortalConfig
        val remoteUrl = remote?.resolvedMobileUrl().orEmpty()
        val remoteVer = remote?.resolvedPackVersion().orEmpty()
        val hasUpdate = if (remoteUrl.isNotEmpty()) {
            !present ||
                remoteUrl != installedUrl ||
                (remoteVer.isNotEmpty() && remoteVer != installedVer)
        } else {
            !present
        }

        _uiState.update {
            it.copy(
                isInstalled = present,
                installedVersion = installedVer,
                mcVersion = ServerPackPrefs.installedMcVersion.ifBlank { DEFAULT_GAME_VERSION },
                hasUpdate = hasUpdate,
            )
        }
    }

    /**
     * Chamado ao abrir o app: verifica o pacote do celular no site e instala/atualiza
     * automaticamente se ainda não estiver instalado ou se houver nova versão.
     */
    fun checkAndAutoSync(context: Context) {
        if (autoSyncTriggeredForSession || _activeInstaller.value != null) return
        autoSyncTriggeredForSession = true
        val appContext = context.applicationContext

        scope.launch {
            _uiState.update { it.copy(isChecking = true, lastError = null) }
            try {
                GamePathManager.waitForRefresh()
                VersionsManager.waitForRefresh()
                refreshLocalInstalledStatus()

                val remote = fetchPortalConfig()
                cachedPortalConfig = remote

                val present = isManagedVersionPresent()
                val installedVer = if (present) ServerPackPrefs.installedVersion else ""
                val installedUrl = if (present) ServerPackPrefs.installedUrl else ""
                val remoteUrl = remote.resolvedMobileUrl()
                val remoteVer = remote.resolvedPackVersion()

                val needsInstallOrUpdate = remoteUrl.isNotEmpty() && (
                    !present ||
                        remoteUrl != installedUrl ||
                        (remoteVer.isNotEmpty() && remoteVer != installedVer)
                )

                _uiState.update {
                    it.copy(
                        isChecking = false,
                        isInstalled = present,
                        siteName = remote.resolvedSiteName(),
                        installedVersion = installedVer,
                        remoteVersion = remoteVer,
                        remoteSize = remote.resolvedMobileSize(),
                        hasUpdate = needsInstallOrUpdate,
                        lastError = null,
                    )
                }

                if (needsInstallOrUpdate) {
                    Logger.info(TAG, "Pacote ausente ou desatualizado (local='$installedVer', remoto='$remoteVer'). Iniciando instalação automática.")
                    startInstallOrUpdate(appContext, isAutomatic = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.warning(TAG, "Não foi possível verificar o pacote do servidor na inicialização.", e)
                _uiState.update {
                    it.copy(
                        isChecking = false,
                        lastError = e.getMessageOrToString(),
                    )
                }
            }
        }
    }

    /**
     * Acionado pelo botão "Atualizar pacote" da tela inicial ou pela sincronização automática.
     */
    fun startInstallOrUpdate(
        context: Context,
        isAutomatic: Boolean = false,
    ) {
        if (_activeInstaller.value != null) return
        val appContext = context.applicationContext

        if (isAutomatic) {
            launchInstaller(appContext, isAutomatic = true)
            return
        }

        if (_uiState.value.isChecking) return
        _errorDialog.value = null

        scope.launch {
            _uiState.update { it.copy(isChecking = true, lastError = null) }
            try {
                GamePathManager.waitForRefresh()
                VersionsManager.waitForRefresh()

                val remote = fetchPortalConfig()
                cachedPortalConfig = remote

                val present = isManagedVersionPresent()
                val installedVer = if (present) ServerPackPrefs.installedVersion else ""
                val installedUrl = if (present) ServerPackPrefs.installedUrl else ""
                val remoteUrl = remote.resolvedMobileUrl()
                val remoteVer = remote.resolvedPackVersion()

                val needsInstallOrUpdate = remoteUrl.isNotEmpty() && (
                    !present ||
                        remoteUrl != installedUrl ||
                        (remoteVer.isNotEmpty() && remoteVer != installedVer)
                )

                _uiState.update {
                    it.copy(
                        isChecking = false,
                        isInstalled = present,
                        siteName = remote.resolvedSiteName(),
                        installedVersion = installedVer,
                        remoteVersion = remoteVer,
                        remoteSize = remote.resolvedMobileSize(),
                        hasUpdate = needsInstallOrUpdate,
                        lastError = null,
                    )
                }

                if (remoteUrl.isEmpty()) {
                    _errorDialog.value = "Nenhum link de pacote disponível no site no momento."
                    return@launch
                }

                if (!needsInstallOrUpdate) {
                    scope.launch(Dispatchers.Main) {
                        val msg = if (installedVer.isNotEmpty()) {
                            "O pacote já está na versão mais recente (v$installedVer)!"
                        } else {
                            "O pacote já está na versão mais recente!"
                        }
                        Toast.makeText(appContext, msg, Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }

                launchInstaller(appContext, isAutomatic = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.warning(TAG, "Erro ao verificar atualização do pacote do servidor.", e)
                val msg = e.message?.takeIf { it.isNotBlank() } ?: e.getMessageOrToString()
                _uiState.update {
                    it.copy(
                        isChecking = false,
                        lastError = msg,
                    )
                }
                _errorDialog.value = msg
            }
        }
    }

    private fun launchInstaller(
        appContext: Context,
        isAutomatic: Boolean,
    ) {
        if (_activeInstaller.value != null) return

        _errorDialog.value = null
        val installer = ServerPackInstaller(
            context = appContext,
            scope = scope,
            initialConfig = cachedPortalConfig,
        )
        _activeInstaller.value = installer
        _uiState.update { it.copy(isInstalling = true, lastError = null) }

        installer.start(
            onFinished = { _, cfg ->
                cachedPortalConfig = cfg
                _activeInstaller.value = null
                _uiState.update {
                    it.copy(
                        isChecking = false,
                        isInstalling = false,
                        isInstalled = true,
                        siteName = cfg.resolvedSiteName(),
                        installedVersion = cfg.resolvedPackVersion(),
                        remoteVersion = cfg.resolvedPackVersion(),
                        remoteSize = cfg.resolvedMobileSize(),
                        mcVersion = ServerPackPrefs.installedMcVersion.ifBlank { DEFAULT_GAME_VERSION },
                        hasUpdate = false,
                        lastError = null,
                    )
                }
                scope.launch(Dispatchers.Main) {
                    val ver = cfg.resolvedPackVersion()
                    val msg = if (ver.isNotEmpty()) {
                        "Pacote v$ver pronto para jogar!"
                    } else {
                        "Pacote atualizado! Pronto para jogar."
                    }
                    Toast.makeText(appContext, msg, Toast.LENGTH_LONG).show()
                }
            },
            onCancelled = {
                _activeInstaller.value = null
                _uiState.update { it.copy(isInstalling = false) }
                refreshLocalInstalledStatus()
            },
            onError = { err ->
                Logger.error(TAG, "Erro ao instalar/atualizar pacote do servidor.", err)
                _activeInstaller.value = null
                val msg = err.message?.takeIf { it.isNotBlank() } ?: err.getMessageOrToString()
                _uiState.update { it.copy(isInstalling = false, lastError = msg) }
                refreshLocalInstalledStatus()
                if (!isAutomatic) {
                    _errorDialog.value = msg
                } else {
                    scope.launch(Dispatchers.Main) {
                        Toast.makeText(appContext, "Falha ao atualizar pacote: $msg", Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }

    fun cancelInstall() {
        _activeInstaller.value?.cancel()
        _activeInstaller.value = null
        _uiState.update { it.copy(isInstalling = false) }
        refreshLocalInstalledStatus()
    }

    fun dismissError() {
        _errorDialog.value = null
    }
}

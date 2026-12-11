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

package com.movtery.zalithlauncher.ui.screens.content.home

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.movtery.zalithlauncher.R
import com.movtery.zalithlauncher.game.account.AccountsManager
import com.movtery.zalithlauncher.game.account.OfficialUsernameCheckResult
import com.movtery.zalithlauncher.game.account.OfficialUsernameChecker
import com.movtery.zalithlauncher.game.account.isLocalAccount
import com.movtery.zalithlauncher.game.account.isMicrosoftAccount
import com.movtery.zalithlauncher.game.serverpack.AppSelfUpdater
import com.movtery.zalithlauncher.game.serverpack.ServerPackManager
import com.movtery.zalithlauncher.ui.components.BackgroundCard
import com.movtery.zalithlauncher.ui.components.SimpleAlertDialog
import com.movtery.zalithlauncher.ui.screens.content.elements.OfficialUsernameStatusRow
import com.movtery.zalithlauncher.ui.screens.content.elements.OfficialUsernameTakenDialog
import com.movtery.zalithlauncher.ui.screens.content.elements.TitleTaskFlowDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Callback fornecido pela LauncherScreen para abrir o login de conta Microsoft. */
val LocalConnectMicrosoftAccount = staticCompositionLocalOf<() -> Unit> { {} }

/**
 * Cartão na tela inicial com o botão "Atualizar pacote" integrado ao site do servidor.
 */
@Composable
fun ServerPackHomeCard(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val uiState by ServerPackManager.uiState.collectAsStateWithLifecycle()

    val statusText = when {
        uiState.isInstalling -> "Instalando pacote…"
        uiState.isChecking -> "Verificando atualizações…"
        !uiState.isInstalled -> {
            val verSuffix = uiState.remoteVersion.takeIf { it.isNotEmpty() }?.let { " • Pacote v$it" } ?: ""
            "NeoForge ${uiState.mcVersion}$verSuffix"
        }
        uiState.hasUpdate -> {
            val verLabel = uiState.remoteVersion.takeIf { it.isNotEmpty() }?.let { "v$it " } ?: ""
            "NeoForge ${uiState.mcVersion} • Nova versão ${verLabel}disponível"
        }
        uiState.installedVersion.isNotEmpty() -> {
            "NeoForge ${uiState.mcVersion} • Pacote v${uiState.installedVersion} atualizado"
        }
        else -> "NeoForge ${uiState.mcVersion} • Pronto para jogar"
    }

    val buttonLabel = if (uiState.isInstalled) "Atualizar pacote" else "Instalar pacote"
    val buttonIcon = if (uiState.isInstalled) R.drawable.ic_update else R.drawable.ic_download

    BackgroundCard(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_package_2_outlined),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = uiState.siteName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (uiState.hasUpdate && !uiState.isInstalling) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (uiState.hasUpdate || !uiState.isInstalled) {
                Button(
                    enabled = !uiState.isInstalling && !uiState.isChecking,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    onClick = { ServerPackManager.startInstallOrUpdate(context) },
                ) {
                    if (uiState.isInstalling || uiState.isChecking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Icon(
                            painter = painterResource(buttonIcon),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (uiState.isChecking) "Verificando…" else buttonLabel,
                        maxLines = 1,
                    )
                }
            } else {
                FilledTonalButton(
                    enabled = !uiState.isInstalling && !uiState.isChecking,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    onClick = { ServerPackManager.startInstallOrUpdate(context) },
                ) {
                    if (uiState.isChecking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            painter = painterResource(buttonIcon),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (uiState.isChecking) "Verificando…" else buttonLabel,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Caixa na tela inicial para trocar o nome da conta offline rapidamente.
 */
@Composable
fun OfflineAccountHomeCard(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val coroutineScope = rememberCoroutineScope()
    val currentAccount by AccountsManager.currentAccountFlow.collectAsStateWithLifecycle()
    val allAccounts by AccountsManager.accountsFlow.collectAsStateWithLifecycle()

    val isUsingMicrosoft = currentAccount?.isMicrosoftAccount() == true
    val offlineName = remember(currentAccount, allAccounts) {
        currentAccount?.takeIf { it.isLocalAccount() }?.username
            ?: allAccounts.firstOrNull { it.isLocalAccount() }?.username
            ?: "Jogador"
    }

    var nameInput by remember { mutableStateOf(offlineName) }
    LaunchedEffect(offlineName) {
        nameInput = offlineName
    }

    var officialCheck by remember {
        mutableStateOf<OfficialUsernameCheckResult>(OfficialUsernameCheckResult.Idle)
    }
    var isCheckingOnSave by remember { mutableStateOf(false) }
    var pendingTakenConfirmation by remember { mutableStateOf<Pair<String, String>?>(null) }

    LaunchedEffect(nameInput) {
        val trimmed = nameInput.trim()
        if (trimmed.isEmpty()) {
            officialCheck = OfficialUsernameCheckResult.Idle
            return@LaunchedEffect
        }
        val cached = OfficialUsernameChecker.getCached(trimmed)
        if (cached != null) {
            officialCheck = cached
        } else {
            delay(450)
            officialCheck = OfficialUsernameCheckResult.Checking
            officialCheck = OfficialUsernameChecker.check(trimmed)
        }
    }

    fun commitName(trimmed: String) {
        if (AccountsManager.saveOfflineUsername(trimmed)) {
            focusManager.clearFocus()
            Toast.makeText(context, "Nome salvo: $trimmed", Toast.LENGTH_SHORT).show()
        }
    }

    fun applyName() {
        val trimmed = nameInput.trim()
        if (trimmed.isEmpty()) {
            Toast.makeText(context, "Digite um nome para jogar.", Toast.LENGTH_SHORT).show()
            return
        }
        if (isCheckingOnSave) return

        val cached = OfficialUsernameChecker.getCached(trimmed)
        if (cached != null) {
            officialCheck = cached
            if (cached is OfficialUsernameCheckResult.Taken) {
                pendingTakenConfirmation = trimmed to cached.officialName
            } else {
                commitName(trimmed)
            }
        } else {
            coroutineScope.launch {
                isCheckingOnSave = true
                officialCheck = OfficialUsernameCheckResult.Checking
                val result = try {
                    OfficialUsernameChecker.check(trimmed)
                } finally {
                    isCheckingOnSave = false
                }
                officialCheck = result
                if (result is OfficialUsernameCheckResult.Taken) {
                    pendingTakenConfirmation = trimmed to result.officialName
                } else {
                    commitName(trimmed)
                }
            }
        }
    }

    BackgroundCard(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_person_outlined),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = if (isUsingMicrosoft) {
                        "Conta Microsoft ativa (${currentAccount?.username.orEmpty()})"
                    } else {
                        "Seu nome no jogo (conta offline)"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { if (it.length <= 20) nameInput = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    isError = officialCheck is OfficialUsernameCheckResult.Taken,
                    placeholder = { Text("Digite seu nome") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { applyName() }),
                )

                FilledTonalButton(
                    enabled = !isCheckingOnSave && nameInput.trim().isNotEmpty() && (isUsingMicrosoft || nameInput.trim() != offlineName),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    onClick = { applyName() },
                ) {
                    if (isCheckingOnSave) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.ic_check),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (isUsingMicrosoft) "Usar offline" else "Salvar",
                        maxLines = 1,
                    )
                }
            }

            OfficialUsernameStatusRow(state = officialCheck)
        }
    }

    pendingTakenConfirmation?.let { (enteredName, officialName) ->
        OfficialUsernameTakenDialog(
            officialName = officialName,
            onUseAnyway = {
                pendingTakenConfirmation = null
                commitName(enteredName)
            },
            onDismiss = {
                pendingTakenConfirmation = null
            },
        )
    }
}

/**
 * Barra inferior mais afastada na tela inicial com os botões "Atualizar app" e "Conectar conta Microsoft".
 */
@Composable
fun MicrosoftLoginHomeCard(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val onConnectMicrosoft = LocalConnectMicrosoftAccount.current
    val currentAccount by AccountsManager.currentAccountFlow.collectAsStateWithLifecycle()
    val appUpdateState by AppSelfUpdater.uiState.collectAsStateWithLifecycle()
    val isMicrosoft = currentAccount?.isMicrosoftAccount() == true

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 20.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (appUpdateState.hasUpdate) {
            Button(
                enabled = !appUpdateState.isDownloading && !appUpdateState.isChecking,
                onClick = { AppSelfUpdater.startSelfUpdate(context) },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                if (appUpdateState.isChecking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_update),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (appUpdateState.isChecking) "Verificando…" else "Atualizar app (nova versão)",
                    maxLines = 1,
                )
            }
        } else {
            OutlinedButton(
                enabled = !appUpdateState.isDownloading && !appUpdateState.isChecking,
                onClick = { AppSelfUpdater.startSelfUpdate(context) },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            ) {
                if (appUpdateState.isChecking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_update),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (appUpdateState.isChecking) "Verificando…" else "Atualizar app",
                    maxLines = 1,
                )
            }
        }

        OutlinedButton(
            onClick = onConnectMicrosoft,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_login),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (isMicrosoft) "Trocar conta Microsoft" else "Conectar conta Microsoft",
                maxLines = 1,
            )
        }
    }
}

/**
 * Exibe o progresso da instalação/atualização do pacote e do próprio app dentro do launcher.
 */
@Composable
fun ServerPackDialogHost(
    onKeepScreenChanged: (Boolean) -> Unit,
) {
    val activeInstaller by ServerPackManager.activeInstaller.collectAsStateWithLifecycle()
    val errorMsg by ServerPackManager.errorDialog.collectAsStateWithLifecycle()
    val appUpdateTasks by AppSelfUpdater.activeTasks.collectAsStateWithLifecycle()
    val appUpdateError by AppSelfUpdater.errorDialog.collectAsStateWithLifecycle()

    LaunchedEffect(activeInstaller != null || appUpdateTasks.isNotEmpty()) {
        onKeepScreenChanged(activeInstaller != null || appUpdateTasks.isNotEmpty())
    }

    val installer = activeInstaller
    if (installer != null) {
        val tasks by installer.tasksFlow.collectAsStateWithLifecycle()
        val logOutput by installer.logOutput.collectAsStateWithLifecycle()
        if (tasks.isNotEmpty()) {
            TitleTaskFlowDialog(
                title = "Atualizando pacote do servidor",
                tasks = tasks,
                onCancel = { ServerPackManager.cancelInstall() },
                logOutput = logOutput,
            )
        }
    }

    if (appUpdateTasks.isNotEmpty()) {
        TitleTaskFlowDialog(
            title = "Atualizando o aplicativo",
            tasks = appUpdateTasks,
            onCancel = { AppSelfUpdater.cancelUpdate() },
        )
    }

    errorMsg?.let { message ->
        SimpleAlertDialog(
            title = "Não foi possível atualizar o pacote",
            text = message,
            confirmText = "OK",
            onDismiss = { ServerPackManager.dismissError() },
        )
    }

    appUpdateError?.let { message ->
        SimpleAlertDialog(
            title = "Não foi possível atualizar o aplicativo",
            text = message,
            confirmText = "OK",
            onDismiss = { AppSelfUpdater.dismissError() },
        )
    }
}

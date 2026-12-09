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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.movtery.zalithlauncher.R
import com.movtery.zalithlauncher.game.serverpack.ServerPackManager
import com.movtery.zalithlauncher.ui.components.BackgroundCard
import com.movtery.zalithlauncher.ui.components.SimpleAlertDialog
import com.movtery.zalithlauncher.ui.screens.content.elements.TitleTaskFlowDialog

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
                    enabled = !uiState.isInstalling,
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
                        text = buttonLabel,
                        maxLines = 1,
                    )
                }
            } else {
                FilledTonalButton(
                    enabled = !uiState.isInstalling,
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
                        text = buttonLabel,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Exibe o progresso da instalação/atualização do pacote dentro do app (sem fechar o launcher).
 */
@Composable
fun ServerPackDialogHost(
    onKeepScreenChanged: (Boolean) -> Unit,
) {
    val activeInstaller by ServerPackManager.activeInstaller.collectAsStateWithLifecycle()
    val errorMsg by ServerPackManager.errorDialog.collectAsStateWithLifecycle()

    LaunchedEffect(activeInstaller != null) {
        onKeepScreenChanged(activeInstaller != null)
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

    errorMsg?.let { message ->
        SimpleAlertDialog(
            title = "Não foi possível atualizar o pacote",
            text = message,
            confirmText = "OK",
            onDismiss = { ServerPackManager.dismissError() },
        )
    }
}

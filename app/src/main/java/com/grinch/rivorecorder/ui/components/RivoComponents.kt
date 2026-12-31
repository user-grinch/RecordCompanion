/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grinch.rivorecorder.R
import com.grinch.rivorecorder.setup.SetupStep
import com.grinch.rivorecorder.system.OemCheckItem
import com.grinch.rivorecorder.ui.theme.CompanionDialog
import com.grinch.rivorecorder.ui.theme.CompanionDialogAction
import com.grinch.rivorecorder.ui.theme.LocalCardRoundness
import com.grinch.rivorecorder.ui.theme.LocalIsDarkTheme
import com.grinch.rivorecorder.ui.theme.RivoColors
import com.grinch.rivorecorder.ui.theme.companionCornerDp

@Composable
fun RivoHeroStatusCard(
    step: SetupStep,
    isDaemonRunning: Boolean,
    isBackgroundReady: Boolean,
    onStartSetup: () -> Unit,
    onRestartDaemon: () -> Unit,
    onOpenRivo: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = LocalIsDarkTheme.current
    val isReady = step == SetupStep.READY && isDaemonRunning

    val statusContainerColor = if (isReady) {
        if (isDark) RivoColors.StatusActiveContainer else RivoColors.StatusActiveContainerLight
    } else {
        if (isDark) RivoColors.StatusWarningContainer else RivoColors.StatusWarningContainerLight
    }
    val statusTextColor = if (isReady) {
        if (isDark) RivoColors.StatusActiveContent else RivoColors.StatusActiveContentLight
    } else {
        if (isDark) RivoColors.StatusWarningContent else RivoColors.StatusWarningContentLight
    }

    val badgeLabel = when {
        isReady && isBackgroundReady -> stringResource(R.string.hero_badge_active)
        isReady -> stringResource(R.string.hero_badge_check_background)
        else -> stringResource(R.string.hero_badge_not_set_up)
    }
    val subtitleText = when {
        isReady && isBackgroundReady ->
            stringResource(R.string.hero_status_ready)

        isReady ->
            stringResource(R.string.hero_status_finish_checks)

        else ->
            stringResource(R.string.hero_status_pair)
    }

    val roundness = LocalCardRoundness.current

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(companionCornerDp(28, roundness)),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    modifier = Modifier.size(48.dp),
                    shape = RoundedCornerShape(companionCornerDp(16, roundness)),
                    color = statusContainerColor
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isReady) Icons.Default.CheckCircle else Icons.Default.Security,
                            contentDescription = null,
                            tint = statusTextColor,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.hero_recorder_label),
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = MaterialTheme.colorScheme.onSurface
                        )

                        Surface(
                            shape = RoundedCornerShape(companionCornerDp(10, roundness)),
                            color = statusContainerColor
                        ) {
                            Text(
                                text = badgeLabel,
                                style = MaterialTheme.typography.labelSmallEmphasized,
                                color = statusTextColor,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(3.dp))

                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 16.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            if (!isReady) {
                Button(
                    onClick = onStartSetup,
                    shape = RoundedCornerShape(companionCornerDp(20, roundness)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.hero_set_up), style = MaterialTheme.typography.labelLargeEmphasized)
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = onRestartDaemon,
                        shape = RoundedCornerShape(companionCornerDp(20, roundness)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.hero_restart), style = MaterialTheme.typography.labelLargeEmphasized)
                    }
                    Button(
                        onClick = onOpenRivo,
                        shape = RoundedCornerShape(companionCornerDp(20, roundness)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.Phone, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.hero_open_rivo), style = MaterialTheme.typography.labelLargeEmphasized)
                    }
                }
            }
        }
    }
}

@Composable
fun RivoOemChecklistRow(
    item: OemCheckItem,
    onActionClick: () -> Unit,
    onToggleManualConfirm: ((Boolean) -> Unit)? = null,
) {
    val isDark = LocalIsDarkTheme.current
    val statusBg = if (item.isReady) {
        if (isDark) RivoColors.StatusActiveContainer else RivoColors.StatusActiveContainerLight
    } else if (item.isCritical) {
        if (isDark) RivoColors.StatusWarningContainer else RivoColors.StatusWarningContainerLight
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val statusTint = if (item.isReady) {
        if (isDark) RivoColors.StatusActiveContent else RivoColors.StatusActiveContentLight
    } else if (item.isCritical) {
        if (isDark) RivoColors.StatusWarningContent else RivoColors.StatusWarningContentLight
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }

    val roundness = LocalCardRoundness.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onActionClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            modifier = Modifier.size(40.dp),
            shape = RoundedCornerShape(companionCornerDp(12, roundness)),
            color = statusBg
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (item.isReady) Icons.Default.CheckCircle else Icons.Outlined.Tune,
                    contentDescription = null,
                    tint = statusTint,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (item.isCritical && !item.isReady) {
                    Surface(
                        shape = RoundedCornerShape(companionCornerDp(8, roundness)),
                        color = statusBg
                    ) {
                        Text(
                            text = stringResource(R.string.badge_required),
                            style = MaterialTheme.typography.labelSmallEmphasized,
                            color = statusTint,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = item.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 16.sp
            )

            if (item.canConfirmManually && onToggleManualConfirm != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onActionClick,
                        shape = RoundedCornerShape(companionCornerDp(12, roundness)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(item.actionLabel, style = MaterialTheme.typography.labelMediumEmphasized)
                    }
                    OutlinedButton(
                        onClick = { onToggleManualConfirm(!item.isReady) },
                        shape = RoundedCornerShape(companionCornerDp(12, roundness)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            if (item.isReady) "${stringResource(R.string.action_done)} ✓" else stringResource(R.string.oem_mark_done),
                            style = MaterialTheme.typography.labelMediumEmphasized
                        )
                    }
                }
            }
        }

        if (!item.canConfirmManually && !item.isReady) {
            Spacer(modifier = Modifier.width(8.dp))
            FilledTonalButton(
                onClick = onActionClick,
                shape = RoundedCornerShape(companionCornerDp(12, roundness)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Text(item.actionLabel, style = MaterialTheme.typography.labelMediumEmphasized)
            }
        }
    }
}

@Composable
fun RivoCreditsDialog(
    onDismiss: () -> Unit
) {
    CompanionDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_credits),
        icon = Icons.Default.Info,
        confirmAction = CompanionDialogAction(
            label = stringResource(R.string.action_ok),
            onClick = onDismiss
        )
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.credits_based_on),
                style = MaterialTheme.typography.bodyMediumEmphasized
            )
            Text(
                // Project names and licences are proper nouns; not translated.
                text = "• jemcik/JemRec — Apache 2.0\n" +
                    "• Khaledhassan12/JOSEPH — Apache 2.0\n" +
                    "• payamsystem/Payam-Call-Assistant — Apache 2.0\n" +
                    "• Genymobile/scrcpy — Apache 2.0\n" +
                    "• MuntashirAkon/libadb-android — Apache 2.0\n" +
                    "• Bouncy Castle & Conscrypt",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp
            )
        }
    }
}

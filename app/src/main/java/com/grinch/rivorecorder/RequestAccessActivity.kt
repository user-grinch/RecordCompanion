/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.grinch.rivorecorder.service.AuthorizedAppsStore
import com.grinch.rivorecorder.service.CallerVerifier
import com.grinch.rivorecorder.ui.theme.RivoRecorderTheme

class RequestAccessActivity : ComponentActivity() {

    companion object {
        const val ACTION_REQUEST_ACCESS = "com.grinch.rivorecorder.action.REQUEST_ACCESS"
        const val EXTRA_GRANTED = "granted"
        const val EXTRA_PACKAGE = "package_name"
        const val EXTRA_CERT_SHA256 = "cert_sha256"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            window.setHideOverlayWindows(true)
        }
        window.decorView.filterTouchesWhenObscured = true

        val callerPackage = callingPackage
        if (callerPackage.isNullOrBlank()) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }

        val pm = packageManager
        val pkgInfo = runCatching {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(callerPackage, PackageManager.GET_SIGNING_CERTIFICATES)
        }.getOrNull()
        val certDigests = pkgInfo?.let { CallerVerifier.extractActiveCertSha256Digests(it) }.orEmpty()
        val primaryCert = certDigests.firstOrNull()
        if (primaryCert == null) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }

        val appLabel = runCatching {
            val ai = pm.getApplicationInfo(callerPackage, 0)
            pm.getApplicationLabel(ai).toString()
        }.getOrDefault(callerPackage)

        if (AuthorizedAppsStore.isAuthorized(this, callerPackage, certDigests)) {
            val data = Intent().apply {
                putExtra(EXTRA_GRANTED, true)
                putExtra(EXTRA_PACKAGE, callerPackage)
                putExtra(EXTRA_CERT_SHA256, primaryCert)
            }
            setResult(Activity.RESULT_OK, data)
            finish()
            return
        }

        setContent {
            RivoRecorderTheme {
                AccessRequestDialog(
                    appLabel = appLabel,
                    packageName = callerPackage,
                    certSha256 = primaryCert,
                    onDeny = {
                        setResult(
                            Activity.RESULT_CANCELED,
                            Intent().putExtra(EXTRA_GRANTED, false)
                        )
                        finish()
                    },
                    onAllow = {
                        AuthorizedAppsStore.authorize(
                            context = this,
                            packageName = callerPackage,
                            label = appLabel,
                            certSha256 = primaryCert,
                        )
                        setResult(
                            Activity.RESULT_OK,
                            Intent().apply {
                                putExtra(EXTRA_GRANTED, true)
                                putExtra(EXTRA_PACKAGE, callerPackage)
                                putExtra(EXTRA_CERT_SHA256, primaryCert)
                            }
                        )
                        finish()
                    },
                )
            }
        }
    }
}

@Composable
private fun AccessRequestDialog(
    appLabel: String,
    packageName: String,
    certSha256: String,
    onDeny: () -> Unit,
    onAllow: () -> Unit,
) {
    val shortFingerprint = certSha256.chunked(8).take(4).joinToString(" ") + "…"
    Dialog(onDismissRequest = onDeny) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(R.string.auth_request_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                Text(
                    text = stringResource(R.string.auth_request_body, appLabel, packageName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = stringResource(R.string.auth_request_cert_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = shortFingerprint,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onDeny,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.auth_action_deny))
                    }
                    Button(
                        onClick = onAllow,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.auth_action_allow))
                    }
                }
            }
        }
    }
}

/*
 * Copyright (c) 2026 jemcik
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.grinch.rivorecorder.setup

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import com.grinch.rivorecorder.R

object PairingNotification {

    private const val CHANNEL_ID = "rivo.recorder.pairing"
    const val NOTIFICATION_ID = 2001
    const val KEY_CODE = "pairing_code"

    fun build(context: Context, text: String? = null, withReply: Boolean = true): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.pairing_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                setSound(null, null)
                setShowBadge(false)
            }
        )

        val builder = Notification.Builder(context, CHANNEL_ID)
            .setContentTitle(context.getString(R.string.pairing_notif_title))
            .setContentText(text ?: context.getString(R.string.pairing_notif_prompt))
            .setStyle(
                Notification.BigTextStyle().bigText(
                    text ?: context.getString(R.string.pairing_notif_prompt_long)
                )
            )
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOnlyAlertOnce(true)
            .setOngoing(withReply)

        if (withReply) {
            val remoteInput = RemoteInput.Builder(KEY_CODE)
                .setLabel(context.getString(R.string.setup_code_label))
                .build()

            val actionIntent = Intent(context, PairingService::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE

            val pendingIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PendingIntent.getForegroundService(context, 0, actionIntent, flags)
            } else {
                PendingIntent.getService(context, 0, actionIntent, flags)
            }

            val action = Notification.Action.Builder(
                null,
                context.getString(R.string.pairing_action_enter_code),
                pendingIntent,
            ).addRemoteInput(remoteInput).build()

            builder.addAction(action)
        }

        return builder.build()
    }

    fun show(context: Context, text: String? = null, withReply: Boolean = true) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, build(context, text, withReply))
    }

    fun dismiss(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancel(NOTIFICATION_ID)
    }
}

/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.client

object RecordCompanionContract {
    const val COMPANION_PACKAGE = "com.grinch.rivorecorder"
    const val SERVICE_CLASS = "com.grinch.rivorecorder.service.RivoRecorderService"

    const val ACTION_BIND_RECORDER = "com.grinch.rivorecorder.action.BIND_RECORDER"
    const val ACTION_REQUEST_ACCESS = "com.grinch.rivorecorder.action.REQUEST_ACCESS"
    const val ACTION_OPEN_RECORDER = "com.grinch.rivorecorder.action.OPEN_RECORDER"
    const val ACTION_STATUS_CHANGED = "com.grinch.rivorecorder.STATUS_CHANGED"

    const val EXTRA_GRANTED = "granted"
    const val EXTRA_PACKAGE = "package_name"
    const val EXTRA_CERT_SHA256 = "cert_sha256"

    const val STATE_IDLE = 0
    const val STATE_RECORDING = 1
    const val STATE_FINALIZING = 2
    const val STATE_PAUSED = 3

    const val ERROR_UNKNOWN = 0
    const val ERROR_DAEMON_OFFLINE = 1
    const val ERROR_START_REFUSED = 2
    const val ERROR_SESSION_OWNED_BY_OTHER = 3
    const val ERROR_BACKGROUND_KILLED = 4
    const val ERROR_UNAUTHORIZED = 5
}

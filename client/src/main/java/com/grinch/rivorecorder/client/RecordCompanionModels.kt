/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.client

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    UNAUTHORIZED,
}

enum class RecordingState(val code: Int) {
    IDLE(RecordCompanionContract.STATE_IDLE),
    RECORDING(RecordCompanionContract.STATE_RECORDING),
    FINALIZING(RecordCompanionContract.STATE_FINALIZING),
    PAUSED(RecordCompanionContract.STATE_PAUSED);

    companion object {
        fun fromCode(code: Int): RecordingState =
            entries.firstOrNull { it.code == code } ?: IDLE
    }
}

enum class CompanionErrorCode(val code: Int) {
    UNKNOWN(RecordCompanionContract.ERROR_UNKNOWN),
    DAEMON_OFFLINE(RecordCompanionContract.ERROR_DAEMON_OFFLINE),
    START_REFUSED(RecordCompanionContract.ERROR_START_REFUSED),
    SESSION_OWNED_BY_OTHER(RecordCompanionContract.ERROR_SESSION_OWNED_BY_OTHER),
    BACKGROUND_KILLED(RecordCompanionContract.ERROR_BACKGROUND_KILLED),
    UNAUTHORIZED(RecordCompanionContract.ERROR_UNAUTHORIZED);

    companion object {
        fun fromCode(code: Int): CompanionErrorCode =
            entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

data class RecordingSnapshot(
    val state: RecordingState = RecordingState.IDLE,
    val durationMs: Long = 0L,
    val activeFileName: String? = null,
)

data class RecorderConfig(
    val autoRecordEnabled: Boolean = true,
    val exactCallTracking: Boolean = true,
    val afterCallNotification: Boolean = false,
    val autoDeleteShortSec: Int = 0,
    val autoDeleteDays: Int = 0,
)

data class AccessResult(
    val granted: Boolean,
    val packageName: String? = null,
    val certSha256: String? = null,
)

sealed interface CompanionEvent {
    data class RecordingReady(val fileName: String) : CompanionEvent
    data class Error(val error: CompanionErrorCode, val message: String?) : CompanionEvent
    data object StatusChanged : CompanionEvent
}

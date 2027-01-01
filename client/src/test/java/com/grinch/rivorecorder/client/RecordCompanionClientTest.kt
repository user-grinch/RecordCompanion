/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.client

import org.junit.Assert.assertEquals
import org.junit.Test

class RecordCompanionClientTest {

    @Test
    fun recordingState_mapsKnownAndUnknownCodes() {
        assertEquals(RecordingState.IDLE, RecordingState.fromCode(RecordCompanionContract.STATE_IDLE))
        assertEquals(RecordingState.RECORDING, RecordingState.fromCode(RecordCompanionContract.STATE_RECORDING))
        assertEquals(RecordingState.FINALIZING, RecordingState.fromCode(RecordCompanionContract.STATE_FINALIZING))
        assertEquals(RecordingState.PAUSED, RecordingState.fromCode(RecordCompanionContract.STATE_PAUSED))
        assertEquals(RecordingState.IDLE, RecordingState.fromCode(999))
    }

    @Test
    fun errorCode_mapsKnownAndUnknownCodes() {
        assertEquals(CompanionErrorCode.DAEMON_OFFLINE, CompanionErrorCode.fromCode(RecordCompanionContract.ERROR_DAEMON_OFFLINE))
        assertEquals(CompanionErrorCode.START_REFUSED, CompanionErrorCode.fromCode(RecordCompanionContract.ERROR_START_REFUSED))
        assertEquals(CompanionErrorCode.SESSION_OWNED_BY_OTHER, CompanionErrorCode.fromCode(RecordCompanionContract.ERROR_SESSION_OWNED_BY_OTHER))
        assertEquals(CompanionErrorCode.BACKGROUND_KILLED, CompanionErrorCode.fromCode(RecordCompanionContract.ERROR_BACKGROUND_KILLED))
        assertEquals(CompanionErrorCode.UNAUTHORIZED, CompanionErrorCode.fromCode(RecordCompanionContract.ERROR_UNAUTHORIZED))
        assertEquals(CompanionErrorCode.UNKNOWN, CompanionErrorCode.fromCode(-42))
    }
}

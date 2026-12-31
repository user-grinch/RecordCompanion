package com.grinch.rivorecorder.aidl;

oneway interface IRecorderCallback {
    void onStateChanged(int stateCode, long durationMs, String activeFileName);
    void onRecordingReady(String fileName);
    void onError(int errorCode, String message);
}

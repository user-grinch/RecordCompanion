package com.grinch.rivorecorder.aidl;

import android.os.ParcelFileDescriptor;

interface IRivoRecorderService {
    boolean isAdbConnected();
    boolean isRecording();
    int startRecording(String phoneNumber, String contactName, boolean isIncoming);
    String stopRecording();
    long getRecordingDurationMs();
    String getActiveBackend();
    boolean isAutoRecordEnabled();
    void setAutoRecordEnabled(boolean enabled);

    void syncConfig(
        boolean autoRecordEnabled,
        boolean exactCallTracking,
        boolean afterCallNotification,
        int autoDeleteShortSec,
        int autoDeleteDays
    );
    void skipCurrentCall();
    int getSetupStepCode();
    boolean isOemBackgroundReady();
    String getOemReadinessSummary();
    boolean restartDaemon();
    String[] listRecordingNames();
    ParcelFileDescriptor openRecordingFd(String fileName);
    boolean deleteRecordingByName(String fileName);
    int cleanupOlderThanDays(int maxAgeDays);

    // Appended in contract v2 (backward compatible — never reorder above)
    int getLiveAudioLevel();
    String[] getVoipApps();
    void setVoipApps(in String[] packages);
    boolean isAnsweringMachineEnabled();
    void syncAnsweringMachineConfig(boolean enabled, int maxMessageSeconds, String route);
    long getGreetingSizeBytes();
    boolean startGreetingRecording();
    long stopGreetingRecording();
    boolean saveRecordedGreeting();
    boolean deleteGreeting();
    boolean sendAnsweringGoAhead(int delayMs, long ringElapsedMs);
    boolean sendAnsweringHandover(String action);
}

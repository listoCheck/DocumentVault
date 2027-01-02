package ru.documentvault.sync;

import java.util.concurrent.TimeUnit;

/** Supply a monotonic clock in milliseconds. Background refresh never counts as user input. */
public final class IdleLock {
    public static final long TIMEOUT_MS = TimeUnit.MINUTES.toMillis(5);
    private long lastInput;
    public void touch(long now) { lastInput = now; }
    public boolean expired(long now) { return now - lastInput >= TIMEOUT_MS; }
}

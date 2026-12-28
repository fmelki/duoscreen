package com.fmelki.duoscreen;

import android.os.Handler;
import android.os.HandlerThread;
import android.view.Choreographer;

/** Ticks once per display refresh, so game frames can be shown at an even rhythm. */
final class VsyncClock implements Choreographer.FrameCallback {
    private final Object lock = new Object();
    private final HandlerThread thread = new HandlerThread("duoscreen-vsync");
    private Handler handler;
    private volatile boolean running = true;
    private long ticks;
    private long lastNs;

    void start() {
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.post(() -> Choreographer.getInstance().postFrameCallback(this));
    }

    void stop() {
        running = false;
        synchronized (lock) {
            lock.notifyAll();
        }
        thread.quitSafely();
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running) {
            return;
        }
        synchronized (lock) {
            lastNs = frameTimeNanos;
            ticks++;
            lock.notifyAll();
        }
        Choreographer.getInstance().postFrameCallback(this);
    }

    /** Waits for the next refresh after {@code seen}. Returns the new tick count, or {@code seen} on timeout. */
    long await(long seen, long timeoutMs) {
        synchronized (lock) {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (ticks == seen && running) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    break;
                }
                try {
                    lock.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return ticks;
        }
    }

    /** When the latest refresh was, on the clock of System.nanoTime. */
    long lastNs() {
        synchronized (lock) {
            return lastNs;
        }
    }
}

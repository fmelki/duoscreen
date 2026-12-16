package com.fmelki.duoscreen;

import java.util.ArrayDeque;

/** Plays short button sequences (used by the touch menu) one emulated frame at a time. */
final class MacroPlayer {
    private static final class Step {
        final int keys;
        int frames;

        Step(int keys, int frames) {
            this.keys = keys;
            this.frames = frames;
        }
    }

    private final ArrayDeque<Step> steps = new ArrayDeque<>();

    /** Queues a button press: hold for 3 frames, then release for {@code gap} frames. */
    synchronized MacroPlayer press(int keys, int gap) {
        steps.add(new Step(keys, 3));
        steps.add(new Step(0, gap));
        return this;
    }

    synchronized MacroPlayer hold(int keys, int frames) {
        steps.add(new Step(keys, frames));
        steps.add(new Step(0, 4));
        return this;
    }

    synchronized boolean busy() {
        return !steps.isEmpty();
    }

    synchronized void clear() {
        steps.clear();
    }

    /** Returns the keys to hold for the next frame and advances the sequence. */
    synchronized int next() {
        Step s = steps.peek();
        if (s == null) {
            return 0;
        }
        int keys = s.keys;
        if (--s.frames <= 0) {
            steps.poll();
        }
        return keys;
    }
}

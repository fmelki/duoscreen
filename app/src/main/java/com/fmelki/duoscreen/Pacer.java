package com.fmelki.duoscreen;

import java.util.Arrays;

/**
 * Decides how many game frames are due at each refresh of the screen, at normal speed. Where the screen allows it,
 * that's exactly one for every refresh (60 Hz) or every second one (120 Hz), so motion stays even. It goes by the
 * time that really passed: a late frame is made up for, and a change of the refresh rate never changes the speed.
 */
final class Pacer {
    private static final int MEASURED = 9;
    private static final int MOST = 4; // game frames at once; after a longer wait the rest is let go

    private final double gameNs;
    private final long[] recent = new long[MEASURED]; // times between refreshes
    private int count;
    private double refreshNs = 1e9 / 60;
    private long lastNs;
    private double elapsed;

    /** Game frames shown per second, compared to the console's own rate. */
    double scale = 1.0;

    Pacer(double gameFps) {
        gameNs = 1e9 / gameFps;
    }

    /** Playback (re)starts: time that passed until now doesn't count. */
    void restart() {
        lastNs = 0;
        elapsed = 0;
    }

    /** timeNs: when the screen last refreshed, or the time now if it hasn't for a while. */
    int framesDue(long timeNs, boolean refreshed) {
        if (lastNs == 0) {
            lastNs = timeNs;
            return 1;
        }
        long passed = timeNs - lastNs;
        if (passed <= 0) {
            return 0;
        }
        lastNs = timeNs;
        if (refreshed) {
            measure(passed);
        }
        // How many refreshes a game frame lasts, if the screen's rate is close enough to a multiple of the game's.
        long each = Math.max(1, Math.round(1e9 / 60 / refreshNs));
        double even = each * refreshNs;
        boolean locked = refreshed && Math.abs(even * 60 / 1e9 - 1) < 0.05;
        double frameNs = locked ? even : gameNs;
        scale = gameNs / frameNs;

        elapsed += passed;
        int due = (int) Math.floor(elapsed / frameNs + (locked ? 0.25 : 0));
        elapsed -= due * frameNs;
        if (locked && Math.abs(elapsed) < frameNs * 0.2) {
            elapsed = 0; // in step with the screen
        }
        if (due > MOST) {
            due = MOST;
            elapsed = 0;
        }
        return due;
    }

    /** The middle one of the latest times ignores missed refreshes, yet follows a real change within a few. */
    private void measure(long passed) {
        recent[count++ % MEASURED] = passed;
        if (count < MEASURED) {
            return;
        }
        long[] sorted = recent.clone();
        Arrays.sort(sorted);
        double middle = sorted[MEASURED / 2];
        if (Math.abs(middle / refreshNs - 1) > 0.05) {
            refreshNs = middle;
        } else if (Math.abs(passed / refreshNs - 1) < 0.1) {
            refreshNs += (passed - refreshNs) * 0.05;
        }
    }
}

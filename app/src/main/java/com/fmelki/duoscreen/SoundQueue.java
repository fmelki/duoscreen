package com.fmelki.duoscreen;

/**
 * Decides how much sound waits between the game and the speaker: as little as this device can keep up with.
 * All amounts are audio frames, measured just before a game frame's sound is added.
 */
final class SoundQueue {
    private final int rate;
    private final int least;
    private final int most;
    private int target;
    private int underruns = -1;
    private int sinceGap = 10_000; // game frames since the last gap in the sound
    private int calm;

    /** Silence to add first, after the queue ran dry. */
    int silence;
    /** Leave this game frame's sound out, because far too much is waiting. */
    boolean skip;
    /** How much sound to make per game frame, compared to normal. */
    double ratio = 1.0;

    SoundQueue(int rate) {
        this.rate = rate;
        least = rate * 14 / 1000;
        target = least;
        most = rate * 50 / 1000;
    }

    int target() {
        return target;
    }

    /** Room the player needs: what waits, plus three game frames of sound. */
    int room() {
        return target + rate * 3 / 60;
    }

    /** Called once per game frame. Returns true when room() has changed. */
    boolean update(int queued, int underrunsSoFar) {
        int before = target;
        if (underruns >= 0 && underrunsSoFar > underruns) {
            // One gap can be a passing hiccup. Another within five seconds means it's too tight for this device.
            if (sinceGap > 15 && sinceGap < 300) {
                target = Math.min(most, target + rate * 5 / 1000);
            }
            sinceGap = 0;
            calm = 0;
        } else {
            sinceGap++;
            if (++calm >= 1200) {
                calm = 0; // twenty quiet seconds: try a little less
                target = Math.max(least, target - rate / 1000);
            }
        }
        underruns = underrunsSoFar;
        silence = queued < rate / 1000 ? target - queued : 0;
        skip = queued > target + rate * 45 / 1000;
        double off = (target - queued - silence) / (double) target;
        // Tiny corrections normally; a firmer one while well over, so a delay never lingers.
        double limit = queued > target * 2 ? 0.02 : (queued < target ? 0.01 : 0.005);
        ratio = 1.0 + Math.max(-limit, Math.min(limit, off * limit));
        return target != before;
    }

    /** Playback (re)starts: gaps from the pause itself don't count. */
    void restart() {
        underruns = -1;
    }
}

package com.fmelki.duoscreen;

/** How far down the touched button is. It drops at once, stays down with the finger and springs back up. */
final class Press {
    private static final long DOWN_MS = 30;
    private static final long SHORTEST_MS = 90; // even a quick tap is seen going down
    private static final long UP_MS = 90;

    private int action;
    private int arg;
    private boolean active;
    private boolean held;
    private long since;
    private long until;

    void down(int action, int arg, long now) {
        this.action = action;
        this.arg = arg;
        active = true;
        held = true;
        since = now;
    }

    void up(long now) {
        if (held) {
            held = false;
            until = Math.max(now, since + SHORTEST_MS);
        }
    }

    boolean held() {
        return held;
    }

    void clear() {
        active = false;
        held = false;
    }

    /** From 0 (up) to 1 (all the way down) for this button. */
    float depth(int action, int arg, long now) {
        if (!active || action != this.action || arg != this.arg) {
            return 0;
        }
        if (held || now < until) {
            return Math.min(1, (now - since + 10) / (float) DOWN_MS);
        }
        return Math.max(0, 1 - (now - until) / (float) UP_MS);
    }

    /** True while the picture still changes, or will without another touch. */
    boolean moving(long now) {
        if (!active) {
            return false;
        }
        if (held) {
            return now - since < DOWN_MS;
        }
        if (now >= until + UP_MS) {
            active = false;
            return false;
        }
        return true;
    }
}

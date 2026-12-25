package com.fmelki.duoscreen;

/** Which part of the world the map page shows. Map positions are in map pixels (0-8191), sizes in panel pixels. */
final class MapCamera {
    /** Panel pixels per map pixel; 0 = the whole world, however big the panel is. */
    float scale;
    /** The map position in the middle of the panel. */
    float x;
    float y;
    /** Keeps the party in the middle. Dragging the map lets go of them. */
    boolean follow = true;

    private float width = 1;
    private float height = 1;
    private float left;
    private float top;
    private float right = 8192;
    private float bottom = 8192;

    /** The panel area, and the part of the world that can be shown. */
    void setBounds(float width, float height, float left, float top, float right, float bottom) {
        this.width = Math.max(1, width);
        this.height = Math.max(1, height);
        this.left = left;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
        if (scale > 0) {
            scale = limit(scale);
        }
        clamp();
    }

    float wholeScale() {
        return Math.min(width / (right - left), height / (bottom - top));
    }

    float closeScale() {
        return Math.max(width / 720f, height / 540f);
    }

    private float limit(float s) {
        return Math.max(wholeScale(), Math.min(closeScale() * 3, s));
    }

    boolean whole() {
        return scale <= 0 || scale <= wholeScale() * 1.01f;
    }

    float shownScale() {
        return whole() ? wholeScale() : scale;
    }

    void party(float px, float py) {
        if (follow) {
            x = px;
            y = py;
            clamp();
        }
    }

    float toPanelX(float mapX) {
        return width / 2 + (mapX - x) * shownScale();
    }

    float toPanelY(float mapY) {
        return height / 2 + (mapY - y) * shownScale();
    }

    /** Fingers moved from (fromX, fromY) to (toX, toY) while spreading by a factor of `spread`. */
    void gesture(float fromX, float fromY, float toX, float toY, float spread) {
        float before = shownScale();
        float mx = x + (fromX - width / 2) / before;
        float my = y + (fromY - height / 2) / before;
        scale = limit(before * spread);
        float now = shownScale();
        // What was under the fingers stays under them.
        x = mx - (toX - width / 2) / now;
        y = my - (toY - height / 2) / now;
        if (!whole()) {
            follow = false;
        }
        clamp();
    }

    /** Zooms in on a spot of the panel, or back out to the whole world. */
    void toggleAt(float px, float py) {
        if (whole()) {
            gesture(px, py, width / 2, height / 2, closeScale() / wholeScale());
        } else {
            showWhole();
        }
    }

    void showWhole() {
        scale = 0;
        follow = true;
        clamp();
    }

    void showParty(float px, float py) {
        if (whole()) {
            scale = limit(closeScale());
        }
        follow = true;
        party(px, py);
    }

    private void clamp() {
        float halfW = width / 2 / shownScale();
        float halfH = height / 2 / shownScale();
        x = right - left <= halfW * 2 ? (left + right) / 2 : Math.max(left + halfW, Math.min(right - halfW, x));
        y = bottom - top <= halfH * 2 ? (top + bottom) / 2 : Math.max(top + halfH, Math.min(bottom - halfH, y));
    }

    /** The detailed picture this view needs: middle x, middle y and map pixels per picture pixel; null if none. */
    int[] detail() {
        float w = width / shownScale() * 1.25f; // a little extra, for moving around
        float h = height / shownScale() * 1.25f;
        int step = (int) Math.ceil(Math.max(w / WorldMap.VIEW_W, h / WorldMap.VIEW_H));
        return step > 4 ? null : new int[] {Math.round(x), Math.round(y), Math.max(1, step)};
    }
}

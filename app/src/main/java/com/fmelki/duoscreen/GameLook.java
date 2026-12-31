package com.fmelki.duoscreen;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;

/**
 * Draws windows and lettering the way the Golden Sun menus do. The letters come from the player's own ROM and the
 * colours from the running game, so nothing of the game is part of the app. Without them it uses similar ones.
 */
final class GameLook {
    private static final int LETTERS = 224;  // from the space (32) up to 255
    private static final int CELL = 10;      // a letter in the atlas, with room for an outline
    private static final int PER_ROW = 16;

    // Places in the window palette
    private static final int WHITE = 1;
    private static final int BLACK = 3;
    private static final int BASE = 4;
    private static final int SHADE = 5;      // three, towards the top and left edges
    private static final int LIGHT = 8;      // three, towards the bottom and right edges
    private static final int DARK_LINE = 11;
    private static final int GREY_LINE = 12;

    private int[] colors = {0, 0xFFFFFFFF, 0, 0xFF000000, 0xFF006B8C, 0xFF006373, 0xFF005A63, 0xFF005252,
        0xFF08739C, 0xFF087BAD, 0xFF088CBD, 0xFF525252, 0xFFA5A5A5};
    private int highlight = 0xFF4AB5D6;

    private byte[] font;
    private Bitmap atlas;                    // letters on top, their outlines below

    private final Paint fill = new Paint();
    private final Paint ink = new Paint();
    private final Paint plain = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private final float dp;

    private float textSize = 12;
    private int textColor = 0xFFFFFFFF;
    private Paint.Align align = Paint.Align.LEFT;

    GameLook(float dp) {
        this.dp = dp;
        ink.setFilterBitmap(false);
        plain.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
    }

    /** The letters from Emulator.nativeTextFont, or null to do without. */
    void setFont(byte[] letters) {
        font = letters;
        atlas = null;
        if (letters == null) {
            return;
        }
        int width = PER_ROW * CELL;
        int half = LETTERS / PER_ROW * CELL;
        int[] pixels = new int[width * half * 2];
        for (int i = 0; i < LETTERS; i++) {
            int left = i % PER_ROW * CELL + 1;
            int top = i / PER_ROW * CELL + 1;
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    if ((letters[i * 9 + y] >> x & 1) == 0) {
                        continue;
                    }
                    pixels[(top + y) * width + left + x] = 0xFFFFFFFF;
                    for (int n = 0; n < 9; n++) {
                        pixels[(half + top + y + n / 3 - 1) * width + left + x + n % 3 - 1] = 0xFFFFFFFF;
                    }
                }
            }
        }
        // Only the shapes matter: an alpha bitmap is drawn in the paint's colour.
        atlas = Bitmap.createBitmap(pixels, width, half * 2, Bitmap.Config.ARGB_8888).extractAlpha();
    }

    /**
     * Follows the game's window colours. Takes its last two background palettes (64 bytes); returns true if that
     * changed anything. Faded or borrowed palettes are ignored.
     */
    static int[] readColors(byte[] palettes) {
        if (entry(palettes, 16 + WHITE) != 0x7FFF || entry(palettes, 16 + BLACK) != 0
                || entry(palettes, 16 + DARK_LINE) != 0x294A || entry(palettes, 16 + GREY_LINE) != 0x5294) {
            return null;
        }
        int[] out = new int[GREY_LINE + 2];
        for (int i = 1; i <= GREY_LINE; i++) {
            out[i] = rgb(entry(palettes, 16 + i));
        }
        boolean menu = entry(palettes, WHITE) == 0x7FFF && entry(palettes, BLACK) == 0
                && entry(palettes, GREY_LINE) == 0x5294;
        out[GREY_LINE + 1] = menu ? rgb(entry(palettes, BASE)) : 0; // the bar behind a chosen line
        return out;
    }

    /** The 16 colours of the menus' small pictures, from the game's first sprite palette (32 bytes), or null if faded. */
    static int[] readIconColors(byte[] palette) {
        if (entry(palette, 15) != 0x7FFF || entry(palette, 1) != 0) {
            return null;
        }
        int[] out = new int[16];
        for (int i = 1; i < 16; i++) {
            out[i] = rgb(entry(palette, i)); // 0 stays see-through
        }
        return out;
    }

    /** Uses colours from readColors. Returns true if they differ from the current ones. */
    boolean setColors(int[] now) {
        boolean changed = false;
        boolean newBase = now[BASE] != colors[BASE];
        for (int i = 1; i <= GREY_LINE; i++) {
            changed |= i != 2 && colors[i] != now[i];
        }
        int bar = now[GREY_LINE + 1];
        if (bar == 0) {
            bar = newBase ? mix(now[BASE], 0xFFFFFFFF, 0.35f) : highlight;
        }
        changed |= bar != highlight;
        highlight = bar;
        System.arraycopy(now, 0, colors, 0, colors.length);
        return changed;
    }

    private static int entry(byte[] p, int i) {
        return (p[i * 2] & 0xFF) | (p[i * 2 + 1] & 0xFF) << 8;
    }

    private static int rgb(int c) {
        int r = c & 31;
        int g = c >> 5 & 31;
        int b = c >> 10 & 31;
        return 0xFF000000 | (r << 3 | r >> 2) << 16 | (g << 3 | g >> 2) << 8 | (b << 3 | b >> 2);
    }

    static int mix(int a, int b, float part) {
        int out = 0xFF000000;
        for (int s = 0; s <= 16; s += 8) {
            int x = a >> s & 0xFF;
            out |= Math.round(x + ((b >> s & 0xFF) - x) * part) << s;
        }
        return out;
    }

    int background() {
        return mix(colors[BASE], 0xFF000000, 0.8f);
    }

    int highlight() {
        return highlight;
    }

    // ---------------------------------------------------------------- windows

    /** Panel pixels per game pixel, for frames. */
    int unit() {
        return Math.max(1, Math.round(dp * 0.85f));
    }

    static final int NORMAL = 0;
    static final int CHOSEN = 1;
    static final int WARNING = 2;
    static final int DISABLED = 3;

    private final RectF face = new RectF();

    /**
     * A button: a window standing out from the panel. depth 0 = up, 1 = pushed all the way in. Returns where its
     * face is now, for the label.
     */
    RectF button(Canvas c, RectF r, int kind, float depth) {
        int u = unit();
        int left = Math.round(r.left);
        int top = Math.round(r.top);
        int right = Math.round(r.right);
        int bottom = Math.round(r.bottom);
        int travel = 4 * u;
        int down = kind == DISABLED ? travel : Math.round(depth * 4) * u; // whole game pixels
        // The side below the face, which disappears as it goes in
        if (down < travel) {
            int from = bottom - travel - 4 * u;
            rect(c, left, from, right, bottom - u, 0xFF000000);
            rect(c, left + u, from, right - u, bottom, 0xFF000000);
            rect(c, left + u, from, right - u, bottom - u, tint(colors[SHADE + 1], kind));
        }
        face.set(left, top + down, right, bottom - travel + down);
        window(c, face, kind, down > 0 && kind != DISABLED);
        return face;
    }

    /** A window with the game's frame, and its shading along the inside. */
    void window(Canvas c, RectF r, int kind) {
        window(c, r, kind, false);
    }

    private void window(Canvas c, RectF r, int kind, boolean pushed) {
        int u = unit();
        int left = Math.round(r.left);
        int top = Math.round(r.top);
        int right = Math.round(r.right);
        int bottom = Math.round(r.bottom);
        frame(c, left, top, right, bottom, u, kind);
        int x0 = left + 4 * u;
        int y0 = top + 4 * u;
        int x1 = right - 4 * u;
        int y1 = bottom - 4 * u;
        if (x1 <= x0 || y1 <= y0) {
            return;
        }
        float shadow = pushed ? 0.22f : 0;
        int base = mix(tint(colors[BASE], kind), 0xFF000000, shadow);
        rect(c, x0, y0, x1, y1, base & 0xFFFFFF | Math.round(255 * solid) << 24);
        for (int i = 2; i >= 0; i--) {
            // From the inside out, so the outermost lines end up on top. Pushed in, the shadow is a good deal deeper.
            int dark = mix(tint(colors[SHADE + i], kind), 0xFF000000, shadow * 2);
            int light = mix(tint(colors[LIGHT + i], kind), 0xFF000000, shadow);
            int in = (2 - i) * u;
            rect(c, x0 + in, y1 - in - u, x1 - in, y1 - in, light);
            rect(c, x1 - in - u, y0 + in, x1 - in, y1 - in, light);
            rect(c, x0 + in, y0 + in, x1 - in, y0 + in + u, dark);
            rect(c, x0 + in, y0 + in, x0 + in + u, y1 - in, dark);
        }
    }

    private float solid = 1;

    /** How much of what's behind the following buttons is covered: 1 = all of it. */
    void setSeeThrough(float covered) {
        solid = covered;
    }

    /** Only the frame, for around a picture. */
    void frame(Canvas c, RectF r) {
        frame(c, Math.round(r.left), Math.round(r.top), Math.round(r.right), Math.round(r.bottom), unit(), NORMAL);
    }

    private void frame(Canvas c, int left, int top, int right, int bottom, int u, int kind) {
        int white = kind == WARNING ? 0xFFFFD642 : (kind == DISABLED ? colors[GREY_LINE] : colors[WHITE]);
        int grey = kind == WARNING ? 0xFFC68400 : (kind == DISABLED ? colors[DARK_LINE] : colors[GREY_LINE]);
        // The same four lines on every side, as if lit from the top left: dark, white, grey, black.
        int[] lines = {colors[DARK_LINE], white, grey, colors[BLACK]};
        for (int i = 0; i < 4; i++) {
            int cut = i == 0 ? u : 0; // the corners are rounded off by a pixel
            int a = i * u;
            int far = (3 - i) * u;
            rect(c, left + a + cut, top + a, right - far - cut, top + a + u, lines[i]);
            rect(c, left + a, top + a + cut, left + a + u, bottom - far - cut, lines[i]);
        }
        for (int i = 3; i >= 0; i--) {
            int cut = i == 3 ? u : 0;
            int far = (3 - i) * u;
            int a = i * u;
            rect(c, left + a + cut, bottom - far - u, right - far - cut, bottom - far, lines[i]);
            rect(c, right - far - u, top + a + cut, right - far, bottom - far - cut, lines[i]);
        }
    }

    private int tint(int color, int kind) {
        switch (kind) {
            case CHOSEN: return mix(color, highlight, 0.8f);
            case DISABLED: return mix(color, 0xFF000000, 0.45f);
            default: return color;
        }
    }

    /** A sunken, darker area inside a window. */
    void inset(Canvas c, RectF r) {
        int u = unit();
        rect(c, r.left, r.top, r.right, r.bottom, colors[SHADE + 2]);
        rect(c, r.left + u, r.top + u, r.right, r.bottom, colors[LIGHT + 2]);
        rect(c, r.left + u, r.top + u, r.right - u, r.bottom - u, mix(colors[BASE], 0xFF000000, 0.45f));
    }

    /** The game's meters: blue for what's left, red for what's gone. */
    void meter(Canvas c, float x, float y, float w, float h, int value, int max) {
        int u = unit();
        rect(c, x, y, x + w, y + h, colors[BLACK]);
        float inside = w - 2 * u;
        float left = max > 0 ? inside * Math.max(0, Math.min(1f, value / (float) max)) : 0;
        if (value > 0) {
            left = Math.max(u, left);
        }
        rect(c, x + u, y + u, x + w - u, y + h - u, 0xFFD61810);
        rect(c, x + u, y + u, x + u + left, y + h - u, 0xFF1830FF);
        rect(c, x + u, y + u, x + u + left, y + 2 * u, 0xFF739CFF); // a little shine
    }

    void rect(Canvas c, float left, float top, float right, float bottom, int color) {
        if (right > left && bottom > top) {
            fill.setColor(color);
            c.drawRect(Math.round(left), Math.round(top), Math.round(right), Math.round(bottom), fill);
        }
    }

    // ---------------------------------------------------------------- lettering (used like a Paint)

    void setTextSize(float px) {
        textSize = px;
        plain.setTextSize(px * 0.92f);
    }

    void setColor(int color) {
        textColor = color;
    }

    void setTextAlign(Paint.Align a) {
        align = a;
    }

    /** Panel pixels per game pixel at this text size: always whole, so letters stay sharp. */
    private int letterUnit() {
        return Math.max(1, Math.round(textSize * 0.088f));
    }

    /** The height of a line's letters, from the top of capitals to the bottom of a "g". */
    float height() {
        return atlas == null ? textSize : 8 * letterUnit();
    }

    /** The baseline that centers capitals on y. */
    float centered(float y) {
        return y + (atlas == null ? textSize * 0.33f : 3.5f * letterUnit());
    }

    float measureText(String s) {
        if (atlas == null) {
            return plain.measureText(s);
        }
        int w = 0;
        String t = spell(s);
        for (int i = 0; i < t.length(); i++) {
            w += font[(t.charAt(i) - 32) * 9 + 8];
        }
        return Math.max(0, w - 1) * letterUnit();
    }

    void draw(Canvas c, String s, float x, float y) {
        draw(c, s, x, y, false);
    }

    /** With a black edge all around, to be readable on top of a picture. */
    void drawOutlined(Canvas c, String s, float x, float y) {
        draw(c, s, x, y, true);
    }

    private void draw(Canvas c, String s, float x, float y, boolean outlined) {
        int u = atlas == null ? Math.max(1, Math.round(dp)) : letterUnit();
        if (align != Paint.Align.LEFT) {
            x -= measureText(s) / (align == Paint.Align.CENTER ? 2 : 1);
        }
        x = Math.round(x);
        y = Math.round(y);
        if (atlas == null) {
            plain.setColor(0xFF000000);
            c.drawText(s, x + u, y + u, plain);
            if (outlined) {
                c.drawText(s, x - u, y - u, plain);
            }
            plain.setColor(textColor);
            c.drawText(s, x, y, plain);
            return;
        }
        String t = spell(s);
        float top = y - 7 * u;
        ink.setColor(0xFF000000);
        if (outlined) {
            letters(c, t, x - u, top - u, u, -1, LETTERS / PER_ROW * CELL - 1, CELL);
        } else {
            letters(c, t, x + u, top + u, u, 0, 0, 8);
        }
        ink.setColor(textColor);
        letters(c, t, x, top, u, 0, 0, 8);
    }

    /** The size of a small picture beside text of this size: one of its pixels is as big as one of the letters'. */
    float iconSize() {
        return PsynergyIcons.SIZE * letterUnit();
    }

    void icon(Canvas c, Bitmap picture, float x, float y) {
        picture(c, picture, x, y, iconSize(), 0xFF);
    }

    void picture(Canvas c, Bitmap picture, float x, float y, float size, int alpha) {
        x = Math.round(x);
        y = Math.round(y);
        ink.setColor(alpha << 24 | 0xFFFFFF);
        dst.set(x, y, x + size, y + size);
        c.drawBitmap(picture, null, dst, ink);
    }

    private void letters(Canvas c, String t, float x, float top, int u, int addX, int addY, int size) {
        for (int i = 0; i < t.length(); i++) {
            int n = t.charAt(i) - 32;
            if (n != 0) {
                int sx = n % PER_ROW * CELL + 1 + addX;
                int sy = n / PER_ROW * CELL + 1 + addY;
                src.set(sx, sy, sx + size, sy + size);
                dst.set(x, top, x + size * u, top + size * u);
                c.drawBitmap(atlas, src, dst, ink);
            }
            x += font[n * 9 + 8] * u;
        }
    }

    /** Replaces what the game has no letters for. */
    private String spell(String s) {
        StringBuilder out = null;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean known = ch == ' ' || (ch > 32 && ch < 256 && font[(ch - 32) * 9 + 8] > 0);
            if (known && out == null) {
                continue;
            }
            if (out == null) {
                out = new StringBuilder(s.substring(0, i));
            }
            if (known) {
                out.append(ch);
            } else if (ch == '…') {
                out.append("...");
            } else if (ch == '–' || ch == '—') {
                out.append('-');
            } else if (ch == '’' || ch == '‘') {
                out.append('\'');
            } else if (ch == '×') {
                out.append('x');
            } else {
                out.append(Character.isWhitespace(ch) || Character.isSpaceChar(ch) ? ' ' : '?');
            }
        }
        return out == null ? s : out.toString();
    }
}

package com.fmelki.duoscreen;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** The bottom screen: party status, battle tracker and touch buttons, all drawn on a canvas. */
final class CompanionView extends View {
    interface Listener {
        void onAction(int action);
    }

    static final int A_PSYNERGY = 1;
    static final int A_DJINN = 2;
    static final int A_ITEMS = 3;
    static final int A_STATUS = 4;
    static final int A_L = 5;
    static final int A_R = 6;
    static final int A_FAST = 7;
    static final int A_SAVE = 8;
    static final int A_LOAD = 9;
    static final int A_ENEMY_INFO = 10;
    static final int A_SWAP_AB = 11;

    private static final int BG = 0xFF101317;
    private static final int CARD = 0xFF1C2129;
    private static final int CARD_DIM = 0xFF161A20;
    private static final int TEXT = 0xFFF1F3F6;
    private static final int TEXT_2 = 0xFF9AA3AF;
    private static final int TRACK = 0xFF2A3039;
    private static final int GREEN = 0xFF3DBE7A;
    private static final int AMBER = 0xFFE3A23B;
    private static final int RED = 0xFFE5533D;
    private static final int BLUE = 0xFF3D8BFD;
    private static final int BUTTON = 0xFF232A34;
    private static final int BUTTON_ON = 0xFF2F5D9E;
    private static final int BUTTON_PRESSED = 0xFF3A4554;
    private static final int[] ELEMENT_COLORS = {0xFFC9A227, 0xFF3D8BFD, 0xFFE5533D, 0xFFA970FF};

    private static final class Btn {
        final int action;
        final String label;
        final boolean on;
        final RectF rect = new RectF();

        Btn(int action, String label, boolean on) {
            this.action = action;
            this.label = label;
            this.on = on;
        }
    }

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmp = new RectF();
    private final List<Btn> buttons = new ArrayList<>();
    private final float dp;

    private Listener listener;
    private GameState state;
    private boolean fastOn;
    private boolean enemyInfo = true;
    private boolean swapAB;
    private int pressed;

    CompanionView(Context context) {
        super(context);
        dp = context.getResources().getDisplayMetrics().density;
        stroke.setStyle(Paint.Style.STROKE);
        setKeepScreenOn(true);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setState(GameState s) {
        state = s;
        invalidate();
    }

    void setToggles(boolean fast, boolean enemies, boolean swap) {
        fastOn = fast;
        enemyInfo = enemies;
        swapAB = swap;
        invalidate();
    }

    // ---------------------------------------------------------------- drawing

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(BG);
        float w = getWidth();
        float h = getHeight();
        float pad = 10 * dp;
        buttons.clear();

        GameState s = state;
        boolean battle = s != null && s.inBattle;
        float buttonsTop = layoutButtons(w, h, pad, battle);

        if (s == null) {
            centerText(c, "Starting…", w / 2, buttonsTop / 2, 16, TEXT_2);
        } else if (battle) {
            drawBattle(c, s, pad, w - pad, pad, buttonsTop - pad);
        } else {
            drawField(c, s, pad, w - pad, pad, buttonsTop - pad);
        }
        drawButtons(c);
    }

    private float layoutButtons(float w, float h, float pad, boolean battle) {
        List<List<Btn>> rows = new ArrayList<>();
        if (battle) {
            rows.add(row(new Btn(A_FAST, "Fast forward", fastOn), new Btn(A_SAVE, "Quick save", false),
                    new Btn(A_ENEMY_INFO, enemyInfo ? "Enemy info: on" : "Enemy info: off", enemyInfo)));
        } else {
            rows.add(row(new Btn(A_PSYNERGY, "Psynergy", false), new Btn(A_DJINN, "Djinn", false),
                    new Btn(A_ITEMS, "Items", false), new Btn(A_STATUS, "Status", false)));
            rows.add(row(new Btn(A_L, "L shortcut", false), new Btn(A_R, "R shortcut", false),
                    new Btn(A_FAST, "Fast forward", fastOn)));
            rows.add(row(new Btn(A_SAVE, "Quick save", false), new Btn(A_LOAD, "Quick load", false),
                    new Btn(A_ENEMY_INFO, enemyInfo ? "Enemies: on" : "Enemies: off", enemyInfo),
                    new Btn(A_SWAP_AB, swapAB ? "A/B: swapped" : "A/B: normal", swapAB)));
        }
        float bh = 46 * dp;
        float gap = 6 * dp;
        float top = h - pad - rows.size() * bh - (rows.size() - 1) * gap;
        float y = top;
        for (List<Btn> r : rows) {
            float bw = (w - 2 * pad - (r.size() - 1) * gap) / r.size();
            float x = pad;
            for (Btn b : r) {
                b.rect.set(x, y, x + bw, y + bh);
                buttons.add(b);
                x += bw + gap;
            }
            y += bh + gap;
        }
        return top;
    }

    private static List<Btn> row(Btn... b) {
        List<Btn> l = new ArrayList<>();
        for (Btn x : b) {
            l.add(x);
        }
        return l;
    }

    private void drawButtons(Canvas c) {
        text.setTypeface(Typeface.DEFAULT);
        for (Btn b : buttons) {
            fill.setColor(b.action == pressed ? BUTTON_PRESSED : (b.on ? BUTTON_ON : BUTTON));
            c.drawRoundRect(b.rect, 10 * dp, 10 * dp, fill);
            float size = 14;
            text.setTextSize(size * dp);
            while (text.measureText(b.label) > b.rect.width() - 8 * dp && size > 9) {
                size -= 1;
                text.setTextSize(size * dp);
            }
            text.setColor(TEXT);
            text.setTextAlign(Paint.Align.CENTER);
            c.drawText(b.label, b.rect.centerX(), b.rect.centerY() + size * dp * 0.35f, text);
        }
        text.setTextAlign(Paint.Align.LEFT);
    }

    private void drawField(Canvas c, GameState s, float left, float right, float top, float bottom) {
        List<GameState.Fighter> party = s.party;
        if (party.isEmpty()) {
            centerText(c, "No party yet", (left + right) / 2, (top + bottom) / 2, 16, TEXT_2);
            return;
        }
        int cols = 2;
        int rows = (party.size() + cols - 1) / cols;
        float gap = 8 * dp;
        float cw = (right - left - gap) / cols;
        float ch = Math.min(120 * dp, (bottom - top - (rows - 1) * gap) / rows);
        for (int i = 0; i < party.size(); i++) {
            float x = left + (i % cols) * (cw + gap);
            float y = top + (i / cols) * (ch + gap);
            drawPartyCard(c, party.get(i), x, y, cw, ch);
        }
    }

    private void drawPartyCard(Canvas c, GameState.Fighter f, float x, float y, float w, float h) {
        tmp.set(x, y, x + w, y + h);
        fill.setColor(CARD);
        c.drawRoundRect(tmp, 12 * dp, 12 * dp, fill);
        float p = 10 * dp;
        float line = Math.max(14 * dp, h / 6.2f);
        float ty = y + p + line * 0.75f;

        bold(true);
        text.setTextSize(Math.min(16 * dp, line * 0.95f));
        text.setColor(TEXT);
        c.drawText(f.name, x + p, ty, text);
        bold(false);
        text.setTextAlign(Paint.Align.RIGHT);
        if (f.down()) {
            text.setColor(RED);
            c.drawText("Down", x + w - p, ty, text);
        } else {
            text.setColor(TEXT_2);
            c.drawText("Lv " + f.level, x + w - p, ty, text);
        }
        text.setTextAlign(Paint.Align.LEFT);

        float by = ty + line * 0.45f;
        bar(c, x + p, by, w - 2 * p, 7 * dp, f.hp, f.maxHp, hpColor(f));
        small(c, "HP", f.hp + "/" + f.maxHp, x + p, x + w - p, by + 7 * dp + line * 0.75f);
        by += 7 * dp + line;
        bar(c, x + p, by, w - 2 * p, 7 * dp, f.pp, f.maxPp, BLUE);
        small(c, "PP", f.pp + "/" + f.maxPp, x + p, x + w - p, by + 7 * dp + line * 0.75f);

        // Djinn: a dot per element with the number set (and standby in brackets)
        float dy = by + 7 * dp + line * 1.7f;
        if (dy < y + h - 4 * dp) {
            float slot = (w - 2 * p) / 4;
            text.setTextSize(12 * dp);
            for (int e = 0; e < 4; e++) {
                float dx = x + p + e * slot;
                fill.setColor(ELEMENT_COLORS[e]);
                c.drawCircle(dx + 5 * dp, dy - 4 * dp, 5 * dp, fill);
                String label = String.valueOf(f.djinnSet[e]);
                if (f.djinnStandby[e] > 0) {
                    label += " (" + f.djinnStandby[e] + ")";
                }
                text.setColor(TEXT_2);
                c.drawText(label, dx + 13 * dp, dy, text);
            }
        }
    }

    private void drawBattle(Canvas c, GameState s, float left, float right, float top, float bottom) {
        // Header
        bold(true);
        text.setTextSize(14 * dp);
        text.setColor(TEXT_2);
        c.drawText("Turn order", left, top + 14 * dp, text);
        bold(false);
        String chip = s.locked ? "Locked in" : "Predicted";
        int chipColor = s.locked ? GREEN : AMBER;
        text.setTextSize(12 * dp);
        float cwid = text.measureText(chip) + 16 * dp;
        tmp.set(right - cwid, top, right, top + 20 * dp);
        fill.setColor(withAlpha(chipColor, 0x33));
        c.drawRoundRect(tmp, 8 * dp, 8 * dp, fill);
        text.setColor(chipColor);
        text.setTextAlign(Paint.Align.CENTER);
        c.drawText(chip, tmp.centerX(), tmp.centerY() + 4 * dp, text);
        text.setTextAlign(Paint.Align.LEFT);

        float y = top + 28 * dp;
        float gap = 6 * dp;

        // Party (compact, two columns)
        int cols = 2;
        float cw = (right - left - gap) / cols;
        float ph = 58 * dp;
        for (int i = 0; i < s.party.size(); i++) {
            float x = left + (i % cols) * (cw + gap);
            float yy = y + (i / cols) * (ph + gap);
            drawBattleCard(c, s.party.get(i), x, yy, cw, ph, false);
        }
        int prow = (s.party.size() + cols - 1) / cols;
        y += prow * (ph + gap) + 4 * dp;

        if (!enemyInfo) {
            centerText(c, "Enemy info hidden", (left + right) / 2, Math.min(bottom, y + 30 * dp), 14, TEXT_2);
            return;
        }
        int n = s.enemies.size();
        if (n == 0) {
            return;
        }
        float eh = Math.min(70 * dp, (bottom - y - (n - 1) * gap) / n);
        if (eh < 40 * dp) {
            // Not enough room for one per row: use two columns.
            int rows = (n + 1) / 2;
            eh = Math.min(70 * dp, (bottom - y - (rows - 1) * gap) / rows);
            for (int i = 0; i < n; i++) {
                float x = left + (i % 2) * (cw + gap);
                drawBattleCard(c, s.enemies.get(i), x, y + (i / 2) * (eh + gap), cw, eh, true);
            }
        } else {
            for (int i = 0; i < n; i++) {
                drawBattleCard(c, s.enemies.get(i), left, y + i * (eh + gap), right - left, eh, true);
            }
        }
    }

    private void drawBattleCard(Canvas c, GameState.Fighter f, float x, float y, float w, float h, boolean enemy) {
        tmp.set(x, y, x + w, y + h);
        fill.setColor(f.acted || f.down() ? CARD_DIM : CARD);
        c.drawRoundRect(tmp, 10 * dp, 10 * dp, fill);
        if (f.current) {
            stroke.setColor(TEXT);
            stroke.setStrokeWidth(2 * dp);
            tmp.inset(1 * dp, 1 * dp);
            c.drawRoundRect(tmp, 10 * dp, 10 * dp, stroke);
        }
        float p = 8 * dp;
        float r = 11 * dp;
        float cx = x + p + r;
        float cy = y + p + r;
        int badge = enemy ? RED : BLUE;
        fill.setColor(withAlpha(badge, f.turn > 0 ? 0x44 : 0x18));
        c.drawCircle(cx, cy, r, fill);
        text.setTextSize(12 * dp);
        bold(true);
        text.setColor(f.turn > 0 ? badge : TEXT_2);
        text.setTextAlign(Paint.Align.CENTER);
        c.drawText(f.turn > 0 ? String.valueOf(f.turn) : "–", cx, cy + 4 * dp, text);
        text.setTextAlign(Paint.Align.LEFT);

        text.setTextSize(14 * dp);
        text.setColor(f.acted || f.down() ? TEXT_2 : TEXT);
        c.drawText(f.name, cx + r + 6 * dp, cy + 5 * dp, text);
        bold(false);

        text.setTextSize(12 * dp);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setColor(TEXT_2);
        String right = "AGL " + f.agl;
        if (enemy) {
            right += " · " + f.hp + "/" + f.maxHp;
        }
        c.drawText(right, x + w - p, cy + 4 * dp, text);
        text.setTextAlign(Paint.Align.LEFT);

        float by = cy + r + 5 * dp;
        bar(c, x + p, by, w - 2 * p, (enemy ? 7 : 6) * dp, f.hp, f.maxHp, enemy ? RED : hpColor(f));

        float chipY = by + 10 * dp;
        float chipX = x + p;
        if (!enemy && chipY + 12 * dp < y + h) {
            text.setTextSize(11 * dp);
            text.setColor(TEXT_2);
            c.drawText(f.hp + "/" + f.maxHp + (f.down() ? " · Down" : ""), chipX, chipY + 9 * dp, text);
        }
        if (enemy && chipY + 16 * dp < y + h + 2 * dp) {
            if (f.down()) {
                chipX = chip(c, "Down", RED, chipX, chipY);
            }
            if (f.weakElement >= 0) {
                chip(c, "Weak to " + GameState.ELEMENTS[f.weakElement], ELEMENT_COLORS[f.weakElement], chipX, chipY);
            }
        }
    }

    private float chip(Canvas c, String label, int color, float x, float y) {
        text.setTextSize(11 * dp);
        float w = text.measureText(label) + 12 * dp;
        tmp.set(x, y, x + w, y + 17 * dp);
        fill.setColor(withAlpha(color, 0x33));
        c.drawRoundRect(tmp, 6 * dp, 6 * dp, fill);
        text.setColor(color);
        c.drawText(label, x + 6 * dp, y + 12.5f * dp, text);
        return x + w + 5 * dp;
    }

    private void bar(Canvas c, float x, float y, float w, float h, int v, int max, int color) {
        tmp.set(x, y, x + w, y + h);
        fill.setColor(TRACK);
        c.drawRoundRect(tmp, h / 2, h / 2, fill);
        if (max > 0 && v > 0) {
            float fw = w * Math.min(1f, v / (float) max);
            tmp.set(x, y, x + Math.max(h, fw), y + h);
            fill.setColor(color);
            c.drawRoundRect(tmp, h / 2, h / 2, fill);
        }
    }

    private void small(Canvas c, String label, String value, float left, float right, float y) {
        text.setTextSize(11 * dp);
        text.setColor(TEXT_2);
        c.drawText(label, left, y, text);
        text.setTextAlign(Paint.Align.RIGHT);
        c.drawText(value, right, y, text);
        text.setTextAlign(Paint.Align.LEFT);
    }

    private void centerText(Canvas c, String s, float x, float y, int sizeDp, int color) {
        text.setTextSize(sizeDp * dp);
        text.setColor(color);
        text.setTextAlign(Paint.Align.CENTER);
        c.drawText(s, x, y, text);
        text.setTextAlign(Paint.Align.LEFT);
    }

    private void bold(boolean b) {
        text.setTypeface(b ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    private static int hpColor(GameState.Fighter f) {
        if (f.maxHp <= 0) {
            return GREEN;
        }
        float r = f.hp / (float) f.maxHp;
        return r > 0.5f ? GREEN : (r > 0.25f ? AMBER : RED);
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    // ---------------------------------------------------------------- touch

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX();
        float y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = hit(x, y);
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                int a = hit(x, y);
                if (a != 0 && a == pressed && listener != null) {
                    performClick();
                    listener.onAction(a);
                }
                pressed = 0;
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                pressed = 0;
                invalidate();
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private int hit(float x, float y) {
        for (Btn b : buttons) {
            if (b.rect.contains(x, y)) {
                return b.action;
            }
        }
        return 0;
    }
}

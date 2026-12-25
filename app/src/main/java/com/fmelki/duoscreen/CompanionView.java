package com.fmelki.duoscreen;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.format.DateFormat;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** The bottom screen: party status, battle tracker, touch buttons and settings, drawn on a canvas. */
final class CompanionView extends View {
    interface Listener {
        void onAction(int action, int arg);
    }

    // Actions sent to the listener
    static final int A_PSYNERGY = 1;
    static final int A_DJINN = 2;
    static final int A_ITEMS = 3;
    static final int A_STATUS = 4;
    static final int A_L = 5;
    static final int A_R = 6;
    static final int A_FAST = 7;
    static final int A_QUICK_SAVE = 8;
    static final int A_QUICK_LOAD = 9;
    static final int A_ENEMY_INFO = 10;
    static final int A_SLOT_SAVE = 20;      // arg: slot
    static final int A_SLOT_LOAD = 21;      // arg: slot
    static final int A_SELECT_BUTTON = 22;  // arg: button code
    static final int A_RESET_CONTROLS = 23;
    static final int A_SPEED = 24;          // arg: speed index
    static final int A_PAGE = 25;           // arg: page now showing
    static final int A_ASSIGN = 26;         // arg: Settings function for the selected button
    static final int A_PICKER_DONE = 27;
    static final int A_TURBO = 28;
    static final int A_SWAP = 29;
    static final int A_PANEL_OFF = 30;
    static final int A_IMPORT_SAVE = 31;
    static final int A_EXPORT_SAVE = 32;
    static final int A_TRANSFER = 33;
    static final int A_CAST = 34;           // arg: (party member id << 16) | ability id
    static final int A_GAME = 35;           // arg: index in the game list
    static final int A_ADD_GAME = 36;
    static final int A_WIDE = 37;
    static final int A_NO_SLOWDOWN = 38;
    static final int A_NAMES = 40;          // show all place names, or only visited ones
    private static final int T_ZOOM = 31;   // map close-up on or off, handled here
    private static final int T_FIND = 32;   // map back to the party, handled here
    static final int A_SIZE = 39;           // arg: index into Settings.VIEWS
    static final int NO_BUTTON = Integer.MIN_VALUE;
    private static final int T_PAGE = 30;   // tab press, handled here

    static final int PAGE_MAIN = 0;
    static final int PAGE_STATES = 1;
    static final int PAGE_CONTROLS = 2;
    static final int PAGE_SPEED = 3;
    static final int PAGE_SCREENS = 4;
    static final int PAGE_PSYNERGY = 5;
    static final int PAGE_GAMES = 6;
    static final int PAGE_MAP = 7;

    static final int SLOTS = 6; // slot 0 is the quick-save slot

    static final class Slot {
        boolean exists;
        long time;
        Bitmap thumb;
    }

    private static final int BG = 0xFF101317;
    private static final int CARD = 0xFF1C2129;
    private static final int CARD_DIM = 0xFF161A20;
    private static final int TEXT = 0xFFF1F3F6;
    private static final int TEXT_2 = 0xFF9AA3AF;
    private static final int TEXT_3 = 0xFF6B7380;
    private static final int TRACK = 0xFF2A3039;
    private static final int GREEN = 0xFF3DBE7A;
    private static final int AMBER = 0xFFE3A23B;
    private static final int RED = 0xFFE5533D;
    private static final int BLUE = 0xFF3D8BFD;
    private static final int BUTTON = 0xFF232A34;
    private static final int BUTTON_ON = 0xFF2F5D9E;
    private static final int BUTTON_WARN = 0xFF8A4B12;
    private static final int BUTTON_PRESSED = 0xFF3A4554;
    private static final int[] ELEMENT_COLORS = {0xFFC9A227, 0xFF3D8BFD, 0xFFE5533D, 0xFFA970FF};

    private static final class Btn {
        final int action;
        final int arg;
        final String label;
        final String sub;
        final int style; // 0 normal, 1 on, 2 warning, 3 disabled
        boolean inList;  // part of the scrolling button list
        boolean dimSub;

        final RectF rect = new RectF();

        Btn(int action, int arg, String label, String sub, int style) {
            this.action = action;
            this.arg = arg;
            this.label = label;
            this.sub = sub;
            this.style = style;
        }
    }

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pixels = new Paint();
    private final Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF tmp = new RectF();
    private final List<Btn> buttons = new ArrayList<>();
    private final float dp;

    private Listener listener;
    private GameState state;
    private boolean fastOn;
    private boolean enemyInfo = true;
    private int speedIndex = Settings.DEFAULT_SPEED;
    private int[] ctlCodes = new int[0];
    private String[] ctlNames = new String[0];
    private int[] ctlFuncs = new int[0];
    private int ctlSelected = NO_BUTTON;
    private String turboLabel = "";
    private String fastHoldNames = "";
    private String fastToggleNames = "";
    private float listTop;
    private float listBottom;
    private float scrollY;
    private float downY;
    private float downScroll;
    private boolean dragging;
    private boolean swapped;
    private String panelButtons = "";
    private String swapButtons = "";
    private Slot[] slots = new Slot[SLOTS];
    private int speedPercent;
    private int page = PAGE_MAIN;
    private boolean wide;
    private boolean noSlowdown;
    private int size;
    private String[] gameNames = new String[0];
    private int gamePlaying = -1;
    // Where to go back to when the battle ends
    private boolean battleShown;
    private int pageBeforeBattle = PAGE_MAIN;
    private float scrollBeforeBattle;
    // World map
    private Bitmap worldImage;
    private Bitmap closeUp;
    private int closeX;
    private int closeY;
    private int closeStep = 1;
    private final MapCamera camera = new MapCamera();
    private final android.graphics.RectF mapArea = new android.graphics.RectF();
    private volatile int[] wantedDetail;
    // Fingers on the map
    private boolean onMap;
    private boolean mapMoved;
    private int fingers;
    private float fingerX;
    private float fingerY;
    private float fingerSpread;
    private float tapX;
    private float tapY;
    private long tapTime;
    private boolean outside;
    private int mapX;
    private int mapY;
    private float heading = -90;            // degrees, 0 = right
    private boolean allNames = true;
    private WorldMap.Place[] places = new WorldMap.Place[0];
    private java.util.Set<Integer> visited = new java.util.HashSet<>();
    private int pageBeforeMap = PAGE_MAIN;
    private int confirmSlot = -1;
    private long confirmUntil;
    private Btn pressed;

    CompanionView(Context context) {
        super(context);
        dp = context.getResources().getDisplayMetrics().density;
        stroke.setStyle(Paint.Style.STROKE);
        pixels.setFilterBitmap(false);
        for (int i = 0; i < SLOTS; i++) {
            slots[i] = new Slot();
        }
        setKeepScreenOn(true);
    }

    // ---------------------------------------------------------------- setters (UI thread)

    void setListener(Listener l) {
        listener = l;
    }

    void setState(GameState s) {
        state = s;
        boolean battle = s != null && s.inBattle;
        if (battle && !battleShown) {
            // A battle started: bring up the battle view, whatever was open.
            battleShown = true;
            pageBeforeBattle = page;
            scrollBeforeBattle = scrollY;
            goTo(PAGE_MAIN, 0);
        } else if (!battle && battleShown && s != null) {
            battleShown = false;
            goTo(pageBeforeBattle, scrollBeforeBattle);
        }
        invalidate();
    }

    /** The party moved on the world map, or came out onto it or left it. */
    void setWorld(boolean isOutside, int x, int y) {
        float dx = x - mapX;
        float dy = y - mapY;
        if (outside && (dx != 0 || dy != 0) && Math.abs(dx) + Math.abs(dy) < 200) {
            heading = (float) Math.toDegrees(Math.atan2(dy, dx));
        }
        mapX = x;
        mapY = y;
        if (isOutside != outside) {
            outside = isOutside;
            camera.follow = true;
            // Bring the map up when stepping outside, and go back when walking into a town. During a battle,
            // change what the battle returns to instead.
            int current = battleShown ? pageBeforeBattle : page;
            int next = current;
            if (outside && (current == PAGE_MAIN || current == PAGE_PSYNERGY)) {
                pageBeforeMap = current;
                next = PAGE_MAP;
            } else if (!outside && current == PAGE_MAP) {
                next = pageBeforeMap;
            }
            if (battleShown) {
                pageBeforeBattle = next;
            } else {
                goTo(next, 0);
            }
        }
        if (page == PAGE_MAP) {
            invalidate();
        }
    }

    void setWorldImage(Bitmap image) {
        worldImage = image;
        invalidate();
    }

    void setCloseUp(Bitmap image, int x, int y, int step) {
        closeUp = image;
        closeX = x;
        closeY = y;
        closeStep = step;
        invalidate();
    }

    void setPlaces(WorldMap.Place[] list, java.util.Set<Integer> been, boolean showAll) {
        places = list;
        visited = been;
        allNames = showAll;
        invalidate();
    }

    /** The detailed picture needed for what the map page shows (see MapCamera.detail), or null. Any thread. */
    int[] wantedDetail() {
        return page == PAGE_MAP ? wantedDetail : null;
    }

    private boolean onMainMap() {
        int x = mapX >> 3;
        int y = mapY >> 3;
        return x >= WorldMap.LEFT && x < WorldMap.RIGHT && y >= WorldMap.TOP && y < WorldMap.BOTTOM;
    }

    private void goTo(int newPage, float scroll) {
        scrollY = scroll;
        if (page == newPage) {
            return;
        }
        page = newPage;
        pressed = null;
        dragging = false;
        confirmSlot = -1;
        if (listener != null) {
            listener.onAction(A_PAGE, page);
        }
    }

    /** The open page and the one to return to after a battle, for carrying over to a new panel. */
    int[] pages() {
        return new int[] {page, battleShown ? 1 : 0, pageBeforeBattle, (int) scrollY, (int) scrollBeforeBattle,
            pageBeforeMap, outside ? 1 : 0, camera.follow ? 1 : 0, mapX, mapY,
            Float.floatToIntBits(camera.scale), Math.round(camera.x), Math.round(camera.y)};
    }

    void restorePages(int[] p) {
        page = p[0];
        battleShown = p[1] != 0;
        pageBeforeBattle = p[2];
        scrollY = p[3];
        scrollBeforeBattle = p[4];
        pageBeforeMap = p[5];
        outside = p[6] != 0;
        camera.follow = p[7] != 0;
        mapX = p[8];
        mapY = p[9];
        camera.scale = Float.intBitsToFloat(p[10]);
        camera.x = p[11];
        camera.y = p[12];
        invalidate();
    }

    void setPicture(boolean isWide, boolean isNoSlowdown, int gameSize) {
        size = gameSize;
        wide = isWide;
        noSlowdown = isNoSlowdown;
        invalidate();
    }

    void setGames(String[] names, int playing) {
        gameNames = names;
        gamePlaying = playing;
        invalidate();
    }

    void setToggles(boolean fast, boolean enemies) {
        fastOn = fast;
        enemyInfo = enemies;
        invalidate();
    }

    void setSpeedIndex(int index) {
        speedIndex = index;
        invalidate();
    }

    void setControls(int[] codes, String[] names, int[] funcs, int selected, String turbo,
                     String holdNames, String toggleNames) {
        ctlCodes = codes;
        ctlNames = names;
        ctlFuncs = funcs;
        ctlSelected = selected;
        turboLabel = turbo;
        fastHoldNames = holdNames;
        fastToggleNames = toggleNames;
        invalidate();
    }

    void setSlots(Slot[] s) {
        slots = s;
        invalidate();
    }

    void setSpeedPercent(int percent) {
        if (percent != speedPercent) {
            speedPercent = percent;
            if (page == PAGE_SPEED || fastOn) {
                invalidate();
            }
        }
    }

    void setScreens(boolean isSwapped, String panelNames, String swapNames) {
        swapped = isSwapped;
        panelButtons = panelNames;
        swapButtons = swapNames;
        invalidate();
    }

    void showMain() {
        page = PAGE_MAIN;
        scrollY = 0;
        invalidate();
    }

    int page() {
        return page;
    }

    // ---------------------------------------------------------------- drawing

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(BG);
        buttons.clear();
        float w = getWidth();
        float h = getHeight();
        float pad = 10 * dp;
        switch (page) {
            case PAGE_STATES:
                drawStates(c, w, h, pad);
                break;
            case PAGE_CONTROLS:
                drawControls(c, w, h, pad);
                break;
            case PAGE_SPEED:
                drawSpeed(c, w, h, pad);
                break;
            case PAGE_SCREENS:
                drawScreensPage(c, w, h, pad);
                break;
            case PAGE_MAP:
                drawMap(c, w, h, pad);
                break;
            case PAGE_GAMES:
                drawGames(c, w, h, pad);
                break;
            case PAGE_PSYNERGY:
                drawPsynergyPage(c, w, h, pad);
                break;
            default:
                drawMain(c, w, h, pad);
                break;
        }
        drawButtons(c);
    }

    private String fastLabel() {
        String label = "Fast forward " + Settings.SPEED_LABELS[speedIndex];
        if (fastOn && speedPercent > 0) {
            label += " · " + speedPercent + "%";
        }
        return label;
    }

    private void drawMain(Canvas c, float w, float h, float pad) {
        GameState s = state;
        boolean battle = s != null && s.inBattle;
        List<List<Btn>> rows = new ArrayList<>();
        Btn fast = new Btn(A_FAST, 0, fastLabel(), null, fastOn ? 1 : 0);
        Btn settings = new Btn(T_PAGE, PAGE_STATES, "Settings", null, 0);
        Btn enemies = new Btn(A_ENEMY_INFO, 0, enemyInfo ? "Enemies: on" : "Enemies: off", null, enemyInfo ? 1 : 0);
        if (battle) {
            rows.add(quickRow());
            rows.add(row(enemies, settings));
        } else {
            rows.add(row(new Btn(T_PAGE, PAGE_PSYNERGY, "Psynergy", null, 0), new Btn(A_DJINN, 0, "Djinn", null, 0),
                    new Btn(A_ITEMS, 0, "Items", null, 0), new Btn(A_STATUS, 0, "Status", null, 0)));
            List<Btn> middle = row(new Btn(A_L, 0, "L shortcut", null, 0), new Btn(A_R, 0, "R shortcut", null, 0));
            if (worldImage != null || outside) {
                middle.add(new Btn(T_PAGE, PAGE_MAP, "Map", null, 0));
            }
            middle.add(fast);
            rows.add(middle);
            rows.add(row(new Btn(A_QUICK_SAVE, 0, "Quick save", null, 0), new Btn(A_QUICK_LOAD, 0, "Quick load", null, 0),
                    enemies, settings));
        }
        float top = layoutRowsFromBottom(rows, w, h, pad, 46 * dp);
        if (s == null) {
            centerText(c, "Starting…", w / 2, top / 2, 16, TEXT_2);
        } else if (!s.supported) {
            centerText(c, "Party and battle info works in the Golden Sun games", w / 2, top / 2, 14, TEXT_2);
        } else if (battle) {
            drawBattle(c, s, pad, w - pad, pad, top - pad);
        } else {
            drawField(c, s, pad, w - pad, pad, top - pad);
        }
    }

    /** Fast forward and the quick save, kept in the same place on every playing screen. */
    private List<Btn> quickRow() {
        return row(new Btn(A_FAST, 0, fastLabel(), null, fastOn ? 1 : 0),
                new Btn(A_QUICK_SAVE, 0, "Quick save", null, 0),
                new Btn(A_QUICK_LOAD, 0, "Quick load", null, slots[0].exists ? 0 : 3));
    }

    /** Tabs across the top of the settings pages. Returns the y below them. */
    private float drawTabs(float w, float pad) {
        List<Btn> r = row(
                new Btn(T_PAGE, PAGE_STATES, "Saves", null, page == PAGE_STATES ? 1 : 0),
                new Btn(T_PAGE, PAGE_CONTROLS, "Controls", null, page == PAGE_CONTROLS ? 1 : 0),
                new Btn(T_PAGE, PAGE_SPEED, "Speed", null, page == PAGE_SPEED ? 1 : 0),
                new Btn(T_PAGE, PAGE_SCREENS, "Screens", null, page == PAGE_SCREENS ? 1 : 0),
                new Btn(T_PAGE, PAGE_GAMES, "Games", null, page == PAGE_GAMES ? 1 : 0),
                new Btn(T_PAGE, PAGE_MAIN, "Back", null, 0));
        layoutRow(r, pad, w - pad, pad, 42 * dp);
        return pad + 42 * dp + 10 * dp;
    }

    private void drawStates(Canvas c, float w, float h, float pad) {
        float top = drawTabs(w, pad);
        float importH = 40 * dp;
        float rowGap = 6 * dp;
        float transferTop = h - pad - importH;
        float importTop = transferTop - rowGap - importH;
        layoutRow(row(new Btn(A_IMPORT_SAVE, 0, "Import save (.sav/.srm)", null, 0),
                new Btn(A_EXPORT_SAVE, 0, "Export save (.srm)", null, 0)), pad, w - pad, importTop, importH);
        layoutRow(row(new Btn(A_TRANSFER, 0, "Transfer clear data from Golden Sun 1", null, 0)),
                pad, w - pad, transferTop, importH);
        int cols = 2;
        int rows = (SLOTS + cols - 1) / cols;
        float gap = 8 * dp;
        float cw = (w - 2 * pad - gap) / cols;
        float ch = (importTop - gap - top - (rows - 1) * gap) / rows;
        long now = System.currentTimeMillis();
        for (int i = 0; i < SLOTS; i++) {
            float x = pad + (i % cols) * (cw + gap);
            float y = top + (i / cols) * (ch + gap);
            Slot slot = slots[i];
            tmp.set(x, y, x + cw, y + ch);
            fill.setColor(CARD);
            c.drawRoundRect(tmp, 12 * dp, 12 * dp, fill);
            float p = 8 * dp;

            bold(true);
            text.setTextSize(13 * dp);
            text.setColor(TEXT);
            c.drawText(i == 0 ? "Quick save" : "Slot " + i, x + p, y + p + 11 * dp, text);
            bold(false);
            text.setTextSize(11 * dp);
            text.setColor(TEXT_2);
            text.setTextAlign(Paint.Align.RIGHT);
            c.drawText(slot.exists ? when(slot.time) : "Empty", x + cw - p, y + p + 11 * dp, text);
            text.setTextAlign(Paint.Align.LEFT);

            float bh = 36 * dp;
            float imgTop = y + p + 18 * dp;
            float imgBottom = y + ch - p - bh - 6 * dp;
            float ih = imgBottom - imgTop;
            if (ih > 20 * dp) {
                float iw = Math.min(cw - 2 * p, ih * 1.5f);
                ih = iw / 1.5f;
                float ix = x + (cw - iw) / 2;
                tmp.set(ix, imgTop, ix + iw, imgTop + ih);
                if (slot.thumb != null) {
                    c.drawBitmap(slot.thumb, null, tmp, pixels);
                } else {
                    fill.setColor(CARD_DIM);
                    c.drawRoundRect(tmp, 6 * dp, 6 * dp, fill);
                }
            }

            boolean confirming = confirmSlot == i && now < confirmUntil;
            String saveLabel = confirming ? "Tap to overwrite" : "Save";
            List<Btn> r = row(
                    new Btn(A_SLOT_SAVE, i, saveLabel, null, confirming ? 2 : 0),
                    new Btn(A_SLOT_LOAD, i, "Load", null, slot.exists ? 0 : 3));
            layoutRow(r, x + p, x + cw - p, y + ch - p - bh, bh);
        }
    }

    private void drawControls(Canvas c, float w, float h, float pad) {
        float top = drawTabs(w, pad);
        if (ctlSelected != NO_BUTTON) {
            drawPicker(c, w, h, pad, top);
            return;
        }
        text.setTextSize(12 * dp);
        text.setColor(TEXT_2);
        top = wrapText(c, "Tap a button, or press it on your controller, then choose what it does. "
                + "While this page is open your controller picks buttons here instead of playing.",
                pad, w - pad, top + 8 * dp, 15 * dp) + 10 * dp;

        float bh = 40 * dp;
        float gap = 6 * dp;
        float bottomRow = h - pad - bh;
        layoutRow(row(new Btn(A_TURBO, 0, "Turbo: " + turboLabel, null, 0),
                new Btn(A_RESET_CONTROLS, 0, "Reset to defaults", null, 0)), pad, w - pad, bottomRow, bh);

        listTop = top;
        listBottom = bottomRow - gap;
        float rh = 46 * dp;
        int cols = 2;
        int rows = (ctlCodes.length + cols - 1) / cols;
        float content = rows * (rh + gap) - gap;
        float maxScroll = Math.max(0, content - (listBottom - listTop));
        scrollY = Math.max(0, Math.min(maxScroll, scrollY));
        float cw = (w - 2 * pad - gap) / cols;

        c.save();
        c.clipRect(0, listTop, w, listBottom);
        for (int i = 0; i < ctlCodes.length; i++) {
            float x = pad + (i % cols) * (cw + gap);
            float y = listTop + (i / cols) * (rh + gap) - scrollY;
            int f = ctlFuncs[i];
            Btn b = new Btn(A_SELECT_BUTTON, ctlCodes[i], ctlNames[i], Settings.FUNCTION_NAMES[f], 0);
            b.inList = true;
            b.dimSub = f == Settings.F_NONE;
            b.rect.set(x, y, x + cw, y + rh);
            buttons.add(b);
            drawButton(c, b);
        }
        c.restore();
        if (maxScroll > 0) {
            float trackH = listBottom - listTop;
            float thumbH = Math.max(24 * dp, trackH * trackH / content);
            float thumbY = listTop + (trackH - thumbH) * (scrollY / maxScroll);
            tmp.set(w - 4 * dp, thumbY, w - 1 * dp, thumbY + thumbH);
            fill.setColor(TEXT_3);
            c.drawRoundRect(tmp, 2 * dp, 2 * dp, fill);
        }
    }

    private void drawPicker(Canvas c, float w, float h, float pad, float top) {
        int current = Settings.F_NONE;
        String name = "";
        for (int i = 0; i < ctlCodes.length; i++) {
            if (ctlCodes[i] == ctlSelected) {
                current = ctlFuncs[i];
                name = ctlNames[i];
            }
        }
        bold(true);
        text.setTextSize(15 * dp);
        text.setColor(TEXT);
        c.drawText("What should " + name + " do?", pad, top + 16 * dp, text);
        bold(false);
        text.setTextSize(12 * dp);
        text.setColor(TEXT_2);
        c.drawText("Now: " + Settings.FUNCTION_NAMES[current] + ". Press another button to switch to it.",
                pad, top + 34 * dp, text);
        top += 46 * dp;

        float bh = 40 * dp;
        float gap = 6 * dp;
        float bottomRow = h - pad - bh;
        layoutRow(row(new Btn(A_PICKER_DONE, 0, "Back to the list", null, 0)), pad, w - pad, bottomRow, bh);

        int cols = 4;
        int rows = (Settings.FUNCTION_COUNT + cols - 1) / cols;
        float rh = Math.min(46 * dp, (bottomRow - gap - top - (rows - 1) * gap) / rows);
        float cw = (w - 2 * pad - (cols - 1) * gap) / cols;
        for (int f = 0; f < Settings.FUNCTION_COUNT; f++) {
            float x = pad + (f % cols) * (cw + gap);
            float y = top + (f / cols) * (rh + gap);
            Btn b = new Btn(A_ASSIGN, f, Settings.FUNCTION_NAMES[f], null, f == current ? 1 : 0);
            b.rect.set(x, y, x + cw, y + rh);
            buttons.add(b);
        }
    }

    private void drawSpeed(Canvas c, float w, float h, float pad) {
        float top = drawTabs(w, pad);
        bold(true);
        text.setTextSize(15 * dp);
        text.setColor(TEXT);
        c.drawText("Fast-forward speed", pad, top + 18 * dp, text);
        bold(false);
        top += 30 * dp;

        int n = Settings.SPEEDS.length;
        int cols = 4;
        float gap = 6 * dp;
        float bh = 48 * dp;
        float cw = (w - 2 * pad - (cols - 1) * gap) / cols;
        for (int i = 0; i < n; i++) {
            float x = pad + (i % cols) * (cw + gap);
            float y = top + (i / cols) * (bh + gap);
            Btn b = new Btn(A_SPEED, i, Settings.SPEED_LABELS[i], null, i == speedIndex ? 1 : 0);
            b.rect.set(x, y, x + cw, y + bh);
            buttons.add(b);
        }
        top += ((n + cols - 1) / cols) * (bh + gap) + 14 * dp;

        text.setTextSize(13 * dp);
        text.setColor(TEXT_2);
        StringBuilder help = new StringBuilder();
        if (!fastHoldNames.isEmpty()) {
            help.append("Hold ").append(fastHoldNames).append(" to fast forward. ");
        }
        if (!fastToggleNames.isEmpty()) {
            help.append("Press ").append(fastToggleNames).append(" to switch it on or off. ");
        }
        help.append("The Fast forward button on the game screen leaves it on until you tap it again. "
                + "You can change these buttons on the Controls tab.");
        top = wrapText(c, help.toString(), pad, w - pad, top, 18 * dp) + 18 * dp;

        bold(true);
        text.setTextSize(15 * dp);
        text.setColor(TEXT);
        c.drawText("Running at " + (speedPercent > 0 ? speedPercent + "%" : "…"), pad, top, text);
        bold(false);
        text.setTextSize(12 * dp);
        text.setColor(TEXT_3);
        wrapText(c, "100% is full speed. If this reads lower while fast forward is off, tell Claude the number.",
                pad, w - pad, top + 20 * dp, 16 * dp);
    }

    private void drawPsynergyPage(Canvas c, float w, float h, float pad) {
        float bh = 40 * dp;
        layoutRow(row(new Btn(T_PAGE, PAGE_MAIN, "Back", null, 0),
                new Btn(A_PSYNERGY, 0, "Game's Psynergy menu", null, 0)), pad, w - pad, pad, bh);
        float top = pad + bh + 8 * dp;
        float quickTop = h - pad - 46 * dp;
        layoutRow(quickRow(), pad, w - pad, quickTop, 46 * dp);
        GameState s = state;
        if (s == null || s.inBattle) {
            centerText(c, s == null ? "Starting…" : "Field Psynergy works outside battle",
                    w / 2, (top + h) / 2, 15, TEXT_2);
            return;
        }
        text.setTextSize(12 * dp);
        text.setColor(TEXT_2);
        top = wrapText(c, "Tap a Psynergy to use it. Healing ones ask who to heal on the game screen.",
                pad, w - pad, top + 10 * dp, 15 * dp) + 10 * dp;

        listTop = top;
        listBottom = quickTop - 8 * dp;
        float gap = 6 * dp;
        float rh = 42 * dp;
        float headH = 26 * dp;
        int cols = 3;
        float cw = (w - 2 * pad - (cols - 1) * gap) / cols;

        // Measure first, so scrolling can be clamped.
        float content = 0;
        for (GameState.Fighter f : s.party) {
            if (f.fieldPsynergy.length == 0) {
                continue;
            }
            int rows = (f.fieldPsynergy.length + cols - 1) / cols;
            content += headH + rows * (rh + gap) + 6 * dp;
        }
        if (content == 0) {
            centerText(c, "Nobody in the party has field Psynergy yet", w / 2, (top + h) / 2, 14, TEXT_2);
            return;
        }
        float maxScroll = Math.max(0, content - (listBottom - listTop));
        scrollY = Math.max(0, Math.min(maxScroll, scrollY));

        c.save();
        c.clipRect(0, listTop, w, listBottom);
        float y = listTop - scrollY;
        for (GameState.Fighter f : s.party) {
            if (f.fieldPsynergy.length == 0) {
                continue;
            }
            bold(true);
            text.setTextSize(14 * dp);
            text.setColor(TEXT);
            c.drawText(f.name, pad, y + 17 * dp, text);
            bold(false);
            text.setTextSize(12 * dp);
            text.setColor(TEXT_2);
            text.setTextAlign(Paint.Align.RIGHT);
            c.drawText("PP " + f.pp + "/" + f.maxPp, w - pad, y + 17 * dp, text);
            text.setTextAlign(Paint.Align.LEFT);
            y += headH;
            for (int i = 0; i < f.fieldPsynergy.length; i++) {
                int id = f.fieldPsynergy[i];
                float x = pad + (i % cols) * (cw + gap);
                float yy = y + (i / cols) * (rh + gap);
                Btn b = new Btn(A_CAST, (f.id << 16) | id, GameState.psynergyName(id), null, 0);
                b.inList = true;
                b.rect.set(x, yy, x + cw, yy + rh);
                buttons.add(b);
                drawButton(c, b);
            }
            y += ((f.fieldPsynergy.length + cols - 1) / cols) * (rh + gap) + 6 * dp;
        }
        c.restore();
        if (maxScroll > 0) {
            float trackH = listBottom - listTop;
            float thumbH = Math.max(24 * dp, trackH * trackH / content);
            float thumbY = listTop + (trackH - thumbH) * (scrollY / maxScroll);
            tmp.set(w - 4 * dp, thumbY, w - 1 * dp, thumbY + thumbH);
            fill.setColor(TEXT_3);
            c.drawRoundRect(tmp, 2 * dp, 2 * dp, fill);
        }
    }

    private void drawMap(Canvas c, float w, float h, float pad) {
        float bh = 42 * dp;
        float quickTop = h - pad - 46 * dp;
        mapArea.set(pad, pad + bh + 8 * dp, w - pad, quickTop - 8 * dp);
        android.graphics.RectF area = mapArea;
        boolean main = onMainMap();
        // Places like the far north are kept beside the main map: while there, all of it can be looked at.
        camera.setBounds(area.width(), area.height(),
                main ? WorldMap.LEFT * 8 : 0, main ? WorldMap.TOP * 8 : 0,
                main ? WorldMap.RIGHT * 8 : 8192, main ? WorldMap.BOTTOM * 8 : 8192);
        if (!main && camera.follow && camera.whole()) {
            camera.showParty(mapX, mapY);
        }
        camera.party(mapX, mapY);
        wantedDetail = camera.detail();
        boolean whole = camera.whole();
        List<Btn> bar = row(new Btn(T_PAGE, PAGE_MAIN, "Back", null, 0),
                new Btn(T_PAGE, PAGE_PSYNERGY, "Psynergy", null, 0),
                new Btn(T_ZOOM, 0, whole ? "Close-up" : "Whole world", null, 0));
        if (places.length > 0) {
            bar.add(new Btn(A_NAMES, 0, allNames ? "Names: all" : "Names: visited", null, allNames ? 1 : 0));
        }
        layoutRow(bar, pad, w - pad, pad, bh);
        layoutRow(quickRow(), pad, w - pad, quickTop, 46 * dp);

        fill.setColor(WorldMap.OUTSIDE_COLOR);
        c.drawRoundRect(area, 10 * dp, 10 * dp, fill);
        if (worldImage == null && closeUp == null) {
            centerText(c, outside ? "Drawing the map…" : "Step out onto the world map to see it here",
                    w / 2, area.centerY(), 14, TEXT_2);
            return;
        }
        float scale = camera.shownScale();
        // Where map position 0, 0 would be on the panel
        float ox = area.left + camera.toPanelX(0);
        float oy = area.top + camera.toPanelY(0);
        c.save();
        c.clipRect(area);
        if (main) {
            c.clipRect(ox + WorldMap.LEFT * 8 * scale, oy + WorldMap.TOP * 8 * scale,
                    ox + WorldMap.RIGHT * 8 * scale, oy + WorldMap.BOTTOM * 8 * scale);
        }
        if (worldImage != null) {
            float size = WorldMap.SIZE * 8 * scale;
            tmp.set(ox, oy, ox + size, oy + size);
            c.drawBitmap(worldImage, null, tmp, smooth);
        }
        if (closeUp != null && wantedDetail != null) {
            float s = closeStep * scale;
            float x = ox + closeX * scale;
            float y = oy + closeY * scale;
            tmp.set(x, y, x + closeUp.getWidth() * s, y + closeUp.getHeight() * s);
            c.drawBitmap(closeUp, null, tmp, smooth);
        }
        float px = ox + mapX * scale;
        float py = oy + mapY * scale;
        boolean near = scale >= camera.closeScale() * 0.5f;
        drawPlaces(c, area, ox, oy, scale, near, px, py);
        drawParty(c, px, py);
        c.restore();
        if (!camera.follow) {
            Btn find = new Btn(T_FIND, 0, "Find me", null, 1);
            find.rect.set(area.right - 104 * dp, area.bottom - 48 * dp, area.right - 8 * dp, area.bottom - 8 * dp);
            buttons.add(find);
        }
    }

    private void drawPlaces(Canvas c, android.graphics.RectF area, float ox, float oy, float scale, boolean close,
                            float px, float py) {
        float r = (close ? 5 : 3) * dp;
        for (int i = 0; i < places.length; i++) {
            float x = ox + places[i].x * 8 * scale;
            float y = oy + places[i].y * 8 * scale;
            if (!area.contains(x, y)) {
                continue;
            }
            fill.setColor(0xFF000000);
            c.drawCircle(x, y, r + 1.5f * dp, fill);
            fill.setColor(visited.contains(i) ? GREEN : TEXT);
            c.drawCircle(x, y, r, fill);
        }
        // Names go on nearest first, and any that would overlap are left off.
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < places.length; i++) {
            if (allNames || visited.contains(i)) {
                order.add(i);
            }
        }
        order.sort((a, b) -> Long.compare(distance(places[a]), distance(places[b])));
        List<android.graphics.RectF> used = new ArrayList<>();
        used.add(new android.graphics.RectF(px - 11 * dp, py - 11 * dp, px + 11 * dp, py + 11 * dp));
        text.setTextSize((close ? 13 : 10) * dp);
        bold(true);
        android.graphics.Paint.FontMetrics fm = text.getFontMetrics();
        java.util.Set<String> shown = new java.util.HashSet<>();
        for (int i : order) {
            float x = ox + places[i].x * 8 * scale;
            float y = oy + places[i].y * 8 * scale;
            float tw = text.measureText(places[i].name);
            if (!area.contains(x, y) || shown.contains(places[i].name)) {
                continue;
            }
            float th = fm.descent - fm.ascent;
            float[][] spots = {{x + r + 4 * dp, y - th / 2}, {x - r - 4 * dp - tw, y - th / 2},
                {x - tw / 2, y - r - 3 * dp - th}, {x - tw / 2, y + r + 3 * dp}};
            for (float[] spot : spots) {
                android.graphics.RectF box = new android.graphics.RectF(spot[0], spot[1], spot[0] + tw, spot[1] + th);
                boolean free = area.contains(box);
                for (android.graphics.RectF u : used) {
                    free = free && !android.graphics.RectF.intersects(u, box);
                }
                if (free) {
                    used.add(box);
                    shown.add(places[i].name);
                    text.setColor(0xFF000000);
                    float o = 1.2f * dp;
                    float base = spot[1] - fm.ascent;
                    c.drawText(places[i].name, spot[0] - o, base, text);
                    c.drawText(places[i].name, spot[0] + o, base, text);
                    c.drawText(places[i].name, spot[0], base - o, text);
                    c.drawText(places[i].name, spot[0], base + o, text);
                    text.setColor(0xFFFFFFFF);
                    c.drawText(places[i].name, spot[0], base, text);
                    break;
                }
            }
        }
        bold(false);
    }

    private long distance(WorldMap.Place p) {
        long dx = p.x * 8L - mapX;
        long dy = p.y * 8L - mapY;
        return dx * dx + dy * dy;
    }

    /** An arrow at the party's position, pointing the way they last moved. */
    private void drawParty(Canvas c, float x, float y) {
        fill.setColor(0x55E5533D);
        c.drawCircle(x, y, 13 * dp, fill);
        c.save();
        c.translate(x, y);
        c.rotate(heading);
        for (int pass = 0; pass < 2; pass++) {
            float s = (pass == 0 ? 9.5f : 7) * dp;
            android.graphics.Path arrow = new android.graphics.Path();
            arrow.moveTo(s, 0);
            arrow.lineTo(-s * 0.75f, s * 0.75f);
            arrow.lineTo(-s * 0.35f, 0);
            arrow.lineTo(-s * 0.75f, -s * 0.75f);
            arrow.close();
            fill.setColor(pass == 0 ? 0xFFFFFFFF : RED);
            c.drawPath(arrow, fill);
        }
        c.restore();
    }

    private void drawGames(Canvas c, float w, float h, float pad) {
        float top = drawTabs(w, pad);
        text.setTextSize(12 * dp);
        text.setColor(TEXT_2);
        top = wrapText(c, "Each game keeps its own save and save states. Save in the game before you switch.",
                pad, w - pad, top + 8 * dp, 15 * dp) + 10 * dp;
        float bh = 44 * dp;
        float gap = 6 * dp;
        float addTop = h - pad - bh;
        layoutRow(row(new Btn(A_ADD_GAME, 0, "Add a game (.gba or .zip)", null, 0)), pad, w - pad, addTop, bh);

        listTop = top;
        listBottom = addTop - gap;
        float content = gameNames.length * (bh + gap) - gap;
        float maxScroll = Math.max(0, content - (listBottom - listTop));
        scrollY = Math.max(0, Math.min(maxScroll, scrollY));
        c.save();
        c.clipRect(0, listTop, w, listBottom);
        for (int i = 0; i < gameNames.length; i++) {
            float y = listTop + i * (bh + gap) - scrollY;
            Btn b = new Btn(A_GAME, i, gameNames[i], i == gamePlaying ? "Playing now" : "Tap to play",
                    i == gamePlaying ? 1 : 0);
            b.inList = true;
            b.rect.set(pad, y, w - pad, y + bh);
            buttons.add(b);
            drawButton(c, b);
        }
        c.restore();
    }

    private void drawScreensPage(Canvas c, float w, float h, float pad) {
        float top = drawTabs(w, pad);
        String swapHelp = swapped
                ? "The game is on the bottom screen. Tap to put it back on top."
                : "Puts the game on the bottom screen and this panel on top.";
        if (!swapButtons.isEmpty()) {
            swapHelp += " Shortcut: " + swapButtons + ".";
        }
        String panelHelp = "Frees the bottom screen for another app while you keep playing on top"
                + (swapped ? " (the game moves back to the top screen)" : "")
                + ". To bring this panel back, press "
                + (panelButtons.isEmpty() ? "Back" : panelButtons + " or Back") + ".";

        Btn[] sizes = new Btn[Settings.VIEWS.length];
        for (int i = 0; i < sizes.length; i++) {
            sizes[i] = new Btn(A_SIZE, i, Settings.SIZE_LABELS[i], null, i == size ? 1 : 0);
        }
        top = option(c, w, pad, top, "Game size on the top screen. Small matches the bottom screen.", sizes);
        top = option(c, w, pad, top,
                "Widescreen fills the space around the game. No slowdown keeps big spells smooth.",
                new Btn(A_WIDE, 0, wide ? "Widescreen: on" : "Widescreen: off", null, wide ? 1 : 0),
                new Btn(A_NO_SLOWDOWN, 0, noSlowdown ? "No slowdown: on" : "No slowdown: off", null,
                        noSlowdown ? 1 : 0));
        top = option(c, w, pad, top, swapHelp, new Btn(A_SWAP, 0, "Swap screens", null, swapped ? 1 : 0));
        top = option(c, w, pad, top, panelHelp, new Btn(A_PANEL_OFF, 0, "Turn off this panel", null, 0));

        text.setTextSize(12 * dp);
        text.setColor(TEXT_3);
        wrapText(c, "If the controller stops reaching the game after you use another app, tap the game screen once.",
                pad, w - pad, top + 6 * dp, 15 * dp);
    }

    /** A row of buttons with an explanation under it. Returns the y below them. */
    private float option(Canvas c, float w, float pad, float top, String help, Btn... b) {
        layoutRow(row(b), pad, w - pad, top, 38 * dp);
        text.setTextSize(12 * dp);
        text.setColor(TEXT_2);
        return wrapText(c, help, pad, w - pad, top + 54 * dp, 14 * dp) + 11 * dp;
    }

    private float layoutRowsFromBottom(List<List<Btn>> rows, float w, float h, float pad, float bh) {
        float gap = 6 * dp;
        float top = h - pad - rows.size() * bh - (rows.size() - 1) * gap;
        float y = top;
        for (List<Btn> r : rows) {
            layoutRow(r, pad, w - pad, y, bh);
            y += bh + gap;
        }
        return top;
    }

    private void layoutRow(List<Btn> r, float left, float right, float y, float bh) {
        float gap = 6 * dp;
        float bw = (right - left - (r.size() - 1) * gap) / r.size();
        float x = left;
        for (Btn b : r) {
            b.rect.set(x, y, x + bw, y + bh);
            buttons.add(b);
            x += bw + gap;
        }
    }

    private static List<Btn> row(Btn... b) {
        List<Btn> l = new ArrayList<>();
        for (Btn x : b) {
            l.add(x);
        }
        return l;
    }

    private void drawButtons(Canvas c) {
        for (Btn b : buttons) {
            if (!b.inList) {
                drawButton(c, b);
            }
        }
        text.setTextAlign(Paint.Align.LEFT);
    }

    private void drawButton(Canvas c, Btn b) {
        int color;
        switch (b.style) {
            case 1: color = BUTTON_ON; break;
            case 2: color = BUTTON_WARN; break;
            case 3: color = CARD_DIM; break;
            default: color = BUTTON; break;
        }
        if (b == pressed && b.style != 3) {
            color = BUTTON_PRESSED;
        }
        fill.setColor(color);
        c.drawRoundRect(b.rect, 10 * dp, 10 * dp, fill);
        int textColor = b.style == 3 ? TEXT_3 : TEXT;
        if (b.sub == null) {
            float size = fitText(b.label, 14, b.rect.width() - 10 * dp);
            text.setColor(textColor);
            text.setTextAlign(Paint.Align.CENTER);
            c.drawText(b.label, b.rect.centerX(), b.rect.centerY() + size * dp * 0.35f, text);
            text.setTextAlign(Paint.Align.LEFT);
        } else {
            float inner = b.rect.width() - 16 * dp;
            bold(true);
            fitText(b.label, 13, inner);
            text.setColor(textColor);
            c.drawText(b.label, b.rect.left + 8 * dp, b.rect.centerY() - 2 * dp, text);
            bold(false);
            float subSize = fitText(b.sub, 12, inner);
            text.setColor(b.dimSub ? TEXT_3 : (b.style == 2 ? TEXT : TEXT_2));
            c.drawText(b.sub, b.rect.left + 8 * dp, b.rect.centerY() + subSize * dp + 1 * dp, text);
        }
    }

    /** Sets the text size so s fits in width; returns the size in dp. */
    private float fitText(String s, float sizeDp, float width) {
        float size = sizeDp;
        text.setTextSize(size * dp);
        while (text.measureText(s) > width && size > 9) {
            size -= 1;
            text.setTextSize(size * dp);
        }
        return size;
    }

    /** Draws wrapped text; returns the baseline y of the last line. */
    private float wrapText(Canvas c, String s, float left, float right, float y, float lineHeight) {
        String[] words = s.split(" ");
        StringBuilder line = new StringBuilder();
        for (String word : words) {
            String trial = line.length() == 0 ? word : line + " " + word;
            if (text.measureText(trial) > right - left && line.length() > 0) {
                c.drawText(line.toString(), left, y, text);
                y += lineHeight;
                line = new StringBuilder(word);
            } else {
                line = new StringBuilder(trial);
            }
        }
        if (line.length() > 0) {
            c.drawText(line.toString(), left, y, text);
        }
        return y;
    }

    private String when(long time) {
        Date d = new Date(time);
        return DateFormat.format("MMM d", d) + " " + DateFormat.getTimeFormat(getContext()).format(d);
    }

    // ---------------------------------------------------------------- field and battle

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

    /** Dragging, pinching and double-tapping the map. True if the touch belongs to the map. */
    private boolean mapTouch(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            onMap = page == PAGE_MAP && (worldImage != null || closeUp != null)
                    && mapArea.contains(e.getX(), e.getY()) && hit(e.getX(), e.getY()) == null;
            mapMoved = false;
            fingers = 0;
        }
        if (!onMap) {
            return false;
        }
        if (page != PAGE_MAP || action == MotionEvent.ACTION_CANCEL) {
            onMap = false; // walked into a town or a battle meanwhile
            return true;
        }
        // The middle of all fingers, and how far they are from it. A finger being lifted no longer counts.
        int lifted = action == MotionEvent.ACTION_POINTER_UP ? e.getActionIndex() : -1;
        int n = e.getPointerCount() - (lifted >= 0 ? 1 : 0);
        float mx = 0;
        float my = 0;
        for (int i = 0; i < e.getPointerCount(); i++) {
            if (i != lifted) {
                mx += e.getX(i) / n;
                my += e.getY(i) / n;
            }
        }
        float spread = 0;
        for (int i = 0; i < e.getPointerCount(); i++) {
            if (i != lifted) {
                spread += (float) Math.hypot(e.getX(i) - mx, e.getY(i) - my) / n;
            }
        }
        if (action == MotionEvent.ACTION_UP) {
            if (!mapMoved) {
                boolean twice = e.getEventTime() - tapTime < 350 && Math.hypot(mx - tapX, my - tapY) < 40 * dp;
                tapTime = twice ? 0 : e.getEventTime();
                tapX = mx;
                tapY = my;
                if (twice) {
                    camera.toggleAt(mx - mapArea.left, my - mapArea.top);
                    invalidate();
                }
            }
            onMap = false;
            return true;
        }
        if (n != fingers || action != MotionEvent.ACTION_MOVE) {
            fingers = n; // a finger was added or lifted: carry on from here
            mapMoved |= n > 1;
        } else {
            if (!mapMoved && Math.hypot(mx - fingerX, my - fingerY) < 8 * dp) {
                return true;
            }
            mapMoved = true;
            float grown = n > 1 && fingerSpread > 8 * dp && spread > 8 * dp ? spread / fingerSpread : 1;
            camera.gesture(fingerX - mapArea.left, fingerY - mapArea.top, mx - mapArea.left, my - mapArea.top, grown);
            invalidate();
        }
        fingerX = mx;
        fingerY = my;
        fingerSpread = spread;
        return true;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX();
        float y = e.getY();
        if (mapTouch(e)) {
            return true;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = hit(x, y);
                downY = y;
                downScroll = scrollY;
                dragging = false;
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (listVisible() && downY >= listTop && downY <= listBottom
                        && (dragging || Math.abs(y - downY) > 8 * dp)) {
                    dragging = true;
                    pressed = null;
                    scrollY = downScroll - (y - downY);
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (!dragging) {
                    Btn b = hit(x, y);
                    if (b != null && pressed != null && b.action == pressed.action && b.arg == pressed.arg) {
                        performClick();
                        handle(b);
                    }
                }
                pressed = null;
                dragging = false;
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                pressed = null;
                dragging = false;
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

    private void handle(Btn b) {
        if (b.style == 3) {
            return;
        }
        if (b.action == T_ZOOM) {
            if (camera.whole()) {
                camera.showParty(mapX, mapY);
            } else {
                camera.showWhole();
            }
            invalidate();
            return;
        }
        if (b.action == T_FIND) {
            camera.showParty(mapX, mapY);
            invalidate();
            return;
        }
        if (b.action == T_PAGE) {
            if (page != b.arg) {
                scrollY = 0;
            }
            page = b.arg;
            confirmSlot = -1;
            invalidate();
            if (listener != null) {
                listener.onAction(A_PAGE, page);
            }
            return;
        }
        if (b.action == A_SLOT_SAVE && slots[b.arg].exists) {
            long now = System.currentTimeMillis();
            if (confirmSlot != b.arg || now >= confirmUntil) {
                confirmSlot = b.arg;
                confirmUntil = now + 2500;
                postDelayed(this::invalidate, 2600);
                return;
            }
        }
        confirmSlot = -1;
        if (listener != null) {
            listener.onAction(b.action, b.arg);
        }
    }

    private boolean listVisible() {
        return (page == PAGE_CONTROLS && ctlSelected == NO_BUTTON) || page == PAGE_PSYNERGY || page == PAGE_GAMES;
    }

    private Btn hit(float x, float y) {
        for (Btn b : buttons) {
            if (b.inList && (y < listTop || y > listBottom)) {
                continue;
            }
            if (b.rect.contains(x, y)) {
                return b;
            }
        }
        return null;
    }
}

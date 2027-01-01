package com.fmelki.duoscreen;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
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

        /** A button went down under a finger. Its action follows if the finger is lifted on it. */
        void onPress();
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
    static final int A_VIBRATION = 41;      // how strongly a press on the panel is felt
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
    static final int A_LOOK = 42;           // the look of the Psynergy page changed: save it
    static final int A_PICTURE = 43;        // arg: hero to choose a picture for
    private static final int T_ITEM = 50;   // while customizing. arg as for A_CAST
    private static final int T_ENEMY = 54;  // arg: enemy to look at closely, 0 = back to all
    private static final int T_LOOK = 51;   // arg: what to change
    private static final int T_HERO_UP = 52;
    private static final int T_HERO_DOWN = 53;
    private static final int LOOK_ICONS = 0;
    private static final int LOOK_SPRITES = 1;
    private static final int LOOK_ART = 2;
    private static final int LOOK_RESET = 3;
    private static final int CONFIRM_RESET = 100; // in confirmSlot
    private static final int ROW_DP = 42;   // height of a Psynergy button with its name
    private static final int SPRITE_FROM = 5; // the pixel columns that heroes standing still take up
    private static final int SPRITE_COLUMNS = 22;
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
    static final int PAGE_ARRANGE = 8; // the Psynergy page while customizing it

    static final int SLOTS = 6; // slot 0 is the quick-save slot

    static final class Slot {
        boolean exists;
        long time;
        Bitmap thumb;
    }

    private static final int TEXT = 0xFFFFFFFF;
    private static final int TEXT_2 = 0xFFCDE9F2;
    private static final int TEXT_3 = 0xFF9CC8D6;
    private static final int GREEN = 0xFF7BFF6B;
    private static final int YELLOW = 0xFFFFDE4A;
    private static final int RED = 0xFFFF7B63;
    private static final int[] ELEMENT_COLORS = {0xFFFFCE42, 0xFF8CDEFF, 0xFFFF8C6B, 0xFFE7A5FF};

    private static final class Btn {
        final int action;
        final int arg;
        final String label;
        final String sub;
        final int style; // 0 normal, 1 on, 2 warning, 3 disabled
        boolean inList;  // part of the scrolling button list
        boolean dimSub;
        float size = 14;  // of the label, in dp
        Bitmap icon;      // shown before the label
        boolean square;   // only the picture, no label
        boolean drawn;    // drawn already, by the page
        boolean off;      // looks disabled but can be tapped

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
    private final GameLook text; // the game's lettering and windows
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
    private Btn touched;                 // where the finger went down
    private final Press press = new Press();
    private final Runnable latePress = this::pressTouched;
    private int vibration;
    private final java.util.Map<Integer, Bitmap> icons = new java.util.HashMap<>();
    // By hero
    private final java.util.Map<Integer, Bitmap> sprites = new java.util.HashMap<>();
    private final java.util.Map<Integer, Bitmap> portraits = new java.util.HashMap<>();
    private final java.util.Map<Integer, Integer> portraitColors = new java.util.HashMap<>();
    private final java.util.Map<Integer, Bitmap> pictures = new java.util.HashMap<>(); // the player's own
    private CastLook look = new CastLook();
    private final java.util.Map<EnemyArt.Picture, Bitmap> enemyPictures = new java.util.HashMap<>();
    private int openEnemy;               // its id while looking at one closely, otherwise 0
    private boolean battleScrolls;       // more enemies than fit
    // The party during a battle slides sideways when it's more than the four who fight
    private final RectF partyArea = new RectF();
    private float partyX;
    private float partyMax;              // how far it goes, 0 = all fit
    private float partySpeed;            // while it glides on after being let go, in pixels per millisecond
    private long partyTime;
    private boolean onParty;
    private boolean partyMoved;
    private float enemyHeight;           // of that page's contents
    private int lifted;                  // the Psynergy being moved, as in A_CAST; 0 = none
    private float liftedWidth;
    private float liftedHeight;
    private float liftedSize;
    private final Runnable longPress = this::lift;

    CompanionView(Context context) {
        super(context);
        dp = context.getResources().getDisplayMetrics().density;
        text = new GameLook(dp);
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
        if (!battle) {
            openEnemy = 0;
        }
        if (battle && !battleShown) {
            // A battle started: bring up the battle view, whatever was open.
            battleShown = true;
            partyX = 0;
            partySpeed = 0;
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

    /** The game's lettering (null = none found) and window colours (null = keep the current ones). */
    void setLook(byte[] letters, int[] colors) {
        text.setFont(letters);
        setLookColors(colors);
        invalidate();
    }

    void setLookColors(int[] colors) {
        if (colors != null && text.setColors(colors)) {
            invalidate();
        }
    }

    /** The game's Psynergy pictures by ability, and their 16 colours. Nulls = none (yet). */
    void setIcons(java.util.Map<Integer, byte[]> pictures, int[] colors) {
        icons.clear();
        if (pictures != null && colors != null) {
            int[] pixels = new int[PsynergyIcons.SIZE * PsynergyIcons.SIZE];
            for (java.util.Map.Entry<Integer, byte[]> e : pictures.entrySet()) {
                for (int i = 0; i < pixels.length; i++) {
                    pixels[i] = colors[e.getValue()[i]];
                }
                icons.put(e.getKey(), Bitmap.createBitmap(pixels, PsynergyIcons.SIZE, PsynergyIcons.SIZE,
                        Bitmap.Config.ARGB_8888));
            }
        }
        invalidate();
    }

    /** How the Psynergy page is arranged. Changed here; A_LOOK tells when to save it. */
    void setCastLook(CastLook l) {
        look = l;
        invalidate();
    }

    /** The heroes' pictures from the game, or null. */
    void setHeroArt(HeroArt art) {
        sprites.clear();
        portraits.clear();
        portraitColors.clear();
        for (int i = 0; art != null && i < HeroArt.HEROES; i++) {
            if (art.sprites[i] != null) {
                int[] middle = new int[SPRITE_COLUMNS * HeroArt.SIZE];
                for (int y = 0; y < HeroArt.SIZE; y++) {
                    System.arraycopy(art.sprites[i], y * HeroArt.SIZE + SPRITE_FROM, middle, y * SPRITE_COLUMNS,
                            SPRITE_COLUMNS);
                }
                sprites.put(i, Bitmap.createBitmap(middle, SPRITE_COLUMNS, HeroArt.SIZE, Bitmap.Config.ARGB_8888));
            }
            if (art.portraits[i] != null) {
                portraits.put(i, Bitmap.createBitmap(art.portraits[i], HeroArt.SIZE, HeroArt.SIZE,
                        Bitmap.Config.ARGB_8888));
                portraitColors.put(i, art.portraits[i][0]);
            }
        }
        invalidate();
    }

    /** The player's own picture for a hero. */
    void setPicture(int hero, Bitmap picture) {
        pictures.put(hero, picture);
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
        touched = null;
        putDown();
        press.clear();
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

    private String pictureInfo = "";

    /** One line about the picture being drawn, shown on the Screens page. */
    void setPictureInfo(String line) {
        if (!line.equals(pictureInfo)) {
            pictureInfo = line;
            if (page() == PAGE_SCREENS) {
                invalidate();
            }
        }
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

    /** Strength of the tick when a button is pressed (see Buzzer.LABELS). */
    void setVibration(int level) {
        vibration = level;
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
        c.drawColor(text.background());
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
            case PAGE_ARRANGE:
                drawPsynergyPage(c, w, h, pad);
                break;
            default:
                drawMain(c, w, h, pad);
                break;
        }
        drawButtons(c);
        if (press.moving(SystemClock.uptimeMillis())) {
            postInvalidateOnAnimation();
        }
    }

    private String fastLabel() {
        String speed = Settings.SPEED_LABELS[speedIndex];
        return fastOn && speedPercent > 0 ? "Fast " + speed + " " + speedPercent + "%" : "Fast forward " + speed;
    }

    private void drawMain(Canvas c, float w, float h, float pad) {
        GameState s = state;
        boolean battle = s != null && s.inBattle;
        List<List<Btn>> rows = new ArrayList<>();
        Btn fast = new Btn(A_FAST, 0, fastLabel(), null, fastOn ? 1 : 0);
        Btn settings = new Btn(T_PAGE, PAGE_STATES, "Settings", null, 0);
        Btn enemies = new Btn(A_ENEMY_INFO, 0, enemyInfo ? "Enemies on" : "Enemies off", null, enemyInfo ? 1 : 0);
        if (battle) {
            rows.add(quickRow());
            rows.add(row(enemies, settings));
        } else {
            rows.add(row(new Btn(T_PAGE, PAGE_PSYNERGY, "Psynergy", null, 0), new Btn(A_DJINN, 0, "Djinn", null, 0),
                    new Btn(A_ITEMS, 0, "Items", null, 0), new Btn(A_STATUS, 0, "Status", null, 0)));
            List<Btn> middle = row(new Btn(A_L, 0, "L shortcut", null, 0), new Btn(A_R, 0, "R shortcut", null, 0));
            if (worldImage != null || outside) {
                middle.add(new Btn(T_PAGE, PAGE_MAP, "Map", null, 0));
                fast = new Btn(A_FAST, 0, "Fast " + Settings.SPEED_LABELS[speedIndex], null, fastOn ? 1 : 0);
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
            text.window(c, tmp, GameLook.NORMAL);
            float p = (ch < 74 * dp ? 7 : 10) * dp;

            text.setTextSize(13 * dp);
            text.setColor(TEXT);
            text.draw(c, i == 0 ? "Quick save" : "Slot " + i, x + p, y + p + 11 * dp);
            text.setTextSize(11 * dp);
            text.setColor(TEXT_2);
            text.setTextAlign(Paint.Align.RIGHT);
            text.draw(c, slot.exists ? when(slot.time) : "Empty", x + cw - p, y + p + 11 * dp);
            text.setTextAlign(Paint.Align.LEFT);

            float bh = Math.min(36 * dp, ch - 2 * p - 15 * dp); // below the line above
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
                    text.inset(c, tmp);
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
        layoutRow(row(new Btn(A_TURBO, 0, "Turbo " + turboLabel, null, 0),
                new Btn(A_VIBRATION, 0, "Vibration: " + Buzzer.LABELS[vibration], null, 0),
                new Btn(A_RESET_CONTROLS, 0, "Reset", null, 0)), pad, w - pad, bottomRow, bh);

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
            text.rect(c, tmp.left, tmp.top, tmp.right, tmp.bottom, text.highlight());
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
        text.setTextSize(15 * dp);
        text.setColor(TEXT);
        text.draw(c, "What should " + name + " do?", pad, top + 16 * dp);
        text.setTextSize(12 * dp);
        text.setColor(TEXT_2);
        text.draw(c, "Now: " + Settings.FUNCTION_NAMES[current] + ". Press another button to switch to it.",
                pad, top + 34 * dp);
        top += 46 * dp;

        float bh = 40 * dp;
        float gap = 6 * dp;
        float bottomRow = h - pad - bh;
        layoutRow(row(new Btn(A_PICKER_DONE, 0, "Back to the list", null, 0)), pad, w - pad, bottomRow, bh);

        int cols = 4;
        int rows = (Settings.FUNCTION_COUNT + cols - 1) / cols;
        float rh = Math.min(46 * dp, (bottomRow - gap - top - (rows - 1) * gap) / rows);
        float cw = (w - 2 * pad - (cols - 1) * gap) / cols;
        float size = 16;
        for (int f = 0; f < Settings.FUNCTION_COUNT; f++) {
            size = Math.min(size, fitText(Settings.FUNCTION_NAMES[f], size, cw - 12 * text.unit()));
        }
        for (int f = 0; f < Settings.FUNCTION_COUNT; f++) {
            float x = pad + (f % cols) * (cw + gap);
            float y = top + (f / cols) * (rh + gap);
            Btn b = new Btn(A_ASSIGN, f, Settings.FUNCTION_NAMES[f], null, f == current ? 1 : 0);
            b.size = size;
            b.rect.set(x, y, x + cw, y + rh);
            buttons.add(b);
        }
    }

    private void drawSpeed(Canvas c, float w, float h, float pad) {
        float top = drawTabs(w, pad);
        text.setTextSize(15 * dp);
        text.setColor(TEXT);
        text.draw(c, "Fast-forward speed", pad, top + 18 * dp);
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
            b.size = 16;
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
        top = wrapText(c, help.toString(), pad, w - pad, top, 18 * dp) + 32 * dp;

        text.setTextSize(15 * dp);
        text.setColor(TEXT);
        text.draw(c, "Running at " + (speedPercent > 0 ? speedPercent + "%" : "…"), pad, top);
        text.setTextSize(12 * dp);
        text.setColor(TEXT_3);
        wrapText(c, "100% is full speed. If this reads lower while fast forward is off, tell Claude the number.",
                pad, w - pad, top + 20 * dp, 16 * dp);
    }

    private void drawPsynergyPage(Canvas c, float w, float h, float pad) {
        float bh = 40 * dp;
        boolean arranging = page == PAGE_ARRANGE;
        GameState s = state;
        float top;
        if (arranging) {
            boolean sure = confirmSlot == CONFIRM_RESET && System.currentTimeMillis() < confirmUntil;
            layoutRow(row(new Btn(T_PAGE, PAGE_PSYNERGY, "Done", null, 0),
                    new Btn(T_LOOK, LOOK_RESET, sure ? "Tap again to reset" : "Reset order", null, sure ? 2 : 0)),
                    pad, w - pad, pad, bh);
            layoutRow(row(new Btn(T_LOOK, LOOK_ICONS, look.icons ? "Buttons: icons" : "Buttons: names", null, 0),
                    new Btn(T_LOOK, LOOK_SPRITES, look.sprites ? "Sprites: on" : "Sprites: off", null, 0),
                    new Btn(T_LOOK, LOOK_ART, "Art: " + CastLook.ART_LABELS[look.art], null, 0)),
                    pad, w - pad, pad + bh + 6 * dp, bh);
            top = pad + 2 * bh + 14 * dp;
        } else {
            layoutRow(row(new Btn(T_PAGE, PAGE_MAIN, "Back", null, 0),
                    new Btn(A_PSYNERGY, 0, "Game's Psynergy menu", null, 0),
                    new Btn(T_PAGE, PAGE_ARRANGE, "Customize", null, 0)), pad, w - pad, pad, bh);
            top = pad + bh + 8 * dp;
        }
        float quickTop = h - pad - 46 * dp;
        if (!arranging) {
            layoutRow(quickRow(), pad, w - pad, quickTop, 46 * dp);
        }
        if (s == null || s.inBattle) {
            centerText(c, s == null ? "Starting…" : "Field Psynergy works outside battle",
                    w / 2, (top + h) / 2, 15, TEXT_2);
            return;
        }
        text.setTextSize(12 * dp);
        text.setColor(TEXT_2);
        String help = "Tap a Psynergy to use it. Healing ones ask who to heal on the game screen.";
        if (arranging) {
            help = lifted != 0 ? "Moving " + GameState.psynergyName(lifted & 0xFFFF)
                    : "Hold a Psynergy and drag to move it. Tap one to hide or show it.";
        }
        top = wrapText(c, help, pad, w - pad, top + 10 * dp, 15 * dp) + 10 * dp;
        if (lifted != 0) {
            top = listTop; // the shorter text mustn't make everything jump
        }

        listTop = top;
        listBottom = arranging ? h - pad : quickTop - 8 * dp;
        List<HeroBlock> blocks = new ArrayList<>();
        float content = measureHeroes(blocks, s, w, pad, arranging);
        if (blocks.isEmpty()) {
            boolean any = false;
            for (GameState.Fighter f : s.party) {
                any |= f.fieldPsynergy.length > 0;
            }
            centerText(c, any ? "All Psynergy is hidden. Customize brings it back."
                    : "Nobody in the party has field Psynergy yet", w / 2, (top + h) / 2, 14, TEXT_2);
            return;
        }
        float maxScroll = Math.max(0, content - (listBottom - listTop));
        if (lifted != 0) {
            scrollWhileMoving();
        }
        scrollY = Math.max(0, Math.min(maxScroll, scrollY));

        c.save();
        c.clipRect(0, listTop, w, listBottom);
        for (HeroBlock b : blocks) {
            b.top += listTop - scrollY;
            if (lifted != 0 && lifted >>> 16 == b.hero.id) {
                dropIn(b);
            }
            drawHero(c, b, w, pad, arranging, b == blocks.get(0), b == blocks.get(blocks.size() - 1));
        }
        if (lifted != 0) {
            Btn b = new Btn(T_ITEM, lifted, GameState.psynergyName(lifted & 0xFFFF), null, 1);
            b.icon = icons.get(lifted & 0xFFFF);
            b.square = look.icons;
            b.size = liftedSize;
            float half = liftedWidth / 2;
            b.rect.set(fingerX - half, fingerY - liftedHeight * 0.7f, fingerX + half, fingerY + liftedHeight * 0.3f);
            drawButton(c, b);
        }
        c.restore();
        if (maxScroll > 0) {
            float trackH = listBottom - listTop;
            float thumbH = Math.max(24 * dp, trackH * trackH / content);
            float thumbY = listTop + (trackH - thumbH) * (scrollY / maxScroll);
            tmp.set(w - 4 * dp, thumbY, w - 1 * dp, thumbY + thumbH);
            text.rect(c, tmp.left, tmp.top, tmp.right, tmp.bottom, text.highlight());
        }
    }

    /** One hero on the Psynergy page: picture on the left, name and buttons beside it. */
    private static final class HeroBlock {
        GameState.Fighter hero;
        List<Integer> items;
        float top;
        float height;
        float left;      // of the buttons
        float gridTop;   // from the block's top
        float cellW;
        float cellH;
        float inset;     // room around it for the picture's frame
        int cols;
        float size;      // of the names
        Bitmap art;
        boolean own;     // the player's picture
    }

    private int spriteUnit() {
        return Math.max(1, Math.round(58 * dp / HeroArt.SIZE));
    }

    /** Works out where everything goes. Returns the height of it all. */
    private float measureHeroes(List<HeroBlock> blocks, GameState s, float w, float pad, boolean arranging) {
        float gap = 6 * dp;
        float headH = 26 * dp;
        float size = 16; // one for all of them
        float y = 0;
        List<Integer> party = new ArrayList<>();
        for (GameState.Fighter f : s.party) {
            party.add(f.id);
        }
        for (int id : look.heroes(party)) {
            HeroBlock b = new HeroBlock();
            b.hero = s.party.get(party.indexOf(id));
            b.items = look.abilities(id, b.hero.fieldPsynergy);
            if (!arranging) {
                b.items.removeIf(i -> look.isHidden(id, i));
            }
            if (b.items.isEmpty()) {
                continue;
            }
            b.own = look.art == CastLook.ART_OWN && pictures.containsKey(id);
            b.art = look.art == CastLook.ART_OFF ? null : (b.own ? pictures : portraits).get(id);
            b.inset = b.art == null ? 0 : 8 * dp;
            boolean sprite = look.sprites && sprites.containsKey(id);
            b.left = pad + b.inset + (sprite ? SPRITE_COLUMNS * spriteUnit() + 6 * dp : 0);
            float room = w - pad - b.inset - b.left;
            if (look.icons) {
                b.cellW = ROW_DP * 1.5f * dp;
                b.cellH = b.cellW;
                b.cols = Math.max(1, (int) ((room + gap) / (b.cellW + gap)));
            } else {
                b.cols = 3;
                b.cellW = (room - (b.cols - 1) * gap) / b.cols;
                b.cellH = ROW_DP * dp;
                for (int i : b.items) {
                    float space = b.cellW - 12 * text.unit();
                    if (icons.containsKey(i)) {
                        text.setTextSize(16 * dp);
                        space -= text.iconSize() + 4 * dp;
                    }
                    size = Math.min(size, fitText(GameState.psynergyName(i), size, space));
                }
            }
            b.gridTop = b.inset + headH + (arranging ? 12 * dp : 0); // the arrows need more room than the name
            int rows = (b.items.size() + b.cols - 1) / b.cols;
            b.height = b.gridTop + rows * (b.cellH + gap) - gap + b.inset;
            if (sprite) {
                b.height = Math.max(b.height, 2 * b.inset + HeroArt.SIZE * spriteUnit());
            }
            b.top = y;
            y += b.height + 12 * dp;
            blocks.add(b);
        }
        for (HeroBlock b : blocks) {
            b.size = size;
        }
        return y;
    }

    private void drawHero(Canvas c, HeroBlock b, float w, float pad, boolean arranging, boolean first, boolean last) {
        if (b.top > listBottom || b.top + b.height < listTop) {
            return;
        }
        float gap = 6 * dp;
        GameState.Fighter f = b.hero;
        if (b.art != null) {
            drawArt(c, b, new RectF(pad, b.top, w - pad, b.top + b.height));
        }
        Bitmap sprite = look.sprites ? sprites.get(f.id) : null;
        float textLeft = b.left;
        if (sprite != null) {
            int u = spriteUnit();
            float x = Math.round(pad + b.inset);
            float y = Math.round(b.top + b.inset);
            tmp.set(x, y, x + sprite.getWidth() * u, y + sprite.getHeight() * u);
            c.drawBitmap(sprite, null, tmp, pixels);
        }
        float line = b.top + b.inset + (arranging ? 23 : 17) * dp;
        text.setTextSize(14 * dp);
        text.setColor(TEXT);
        text.drawOutlined(c, f.name, textLeft, line);
        float right = w - pad - b.inset;
        if (arranging) {
            float bh = 34 * dp;
            float bw = 64 * dp;
            List<Btn> tools = new ArrayList<>();
            if (look.art == CastLook.ART_OWN) {
                tools.add(new Btn(A_PICTURE, f.id, "Picture", null, 0));
            }
            tools.add(new Btn(T_HERO_UP, f.id, "Up", null, first ? 3 : 0));
            tools.add(new Btn(T_HERO_DOWN, f.id, "Down", null, last ? 3 : 0));
            float x = right - tools.size() * bw - (tools.size() - 1) * gap;
            for (Btn t : tools) {
                t.inList = true;
                t.size = fitText("Picture", 14, bw - 12 * text.unit());
                t.rect.set(x, b.top + b.inset, x + bw, b.top + b.inset + bh);
                x += bw + gap;
                buttons.add(t);
                drawButton(c, t);
            }
        } else {
            String pp = "PP " + f.pp + "/" + f.maxPp;
            text.setTextSize(12 * dp);
            text.setColor(TEXT_2);
            text.drawOutlined(c, pp, right - text.measureText(pp), line);
        }
        text.setSeeThrough(b.art == null ? 1 : 0.55f);
        for (int i = 0; i < b.items.size(); i++) {
            int id = b.items.get(i);
            int key = f.id << 16 | id;
            float x = b.left + (i % b.cols) * (b.cellW + gap);
            float y = b.top + b.gridTop + (i / b.cols) * (b.cellH + gap);
            if (key == lifted) {
                tmp.set(x, y, x + b.cellW, y + b.cellH); // the gap it would drop into
                text.inset(c, tmp);
                continue;
            }
            boolean off = arranging && look.isHidden(f.id, id);
            Btn btn = new Btn(arranging ? T_ITEM : A_CAST, key, GameState.psynergyName(id), null, 0);
            btn.size = b.size;
            btn.icon = icons.get(id);
            btn.inList = true;
            btn.square = look.icons;
            btn.off = off;
            btn.rect.set(x, y, x + b.cellW, y + b.cellH);
            buttons.add(btn);
            drawButton(c, btn);
        }
        text.setSeeThrough(1);
    }

    /** The hero's picture filling the block, darkened so that names stay easy to read. */
    private void drawArt(Canvas c, HeroBlock b, RectF area) {
        c.save();
        float edge = text.unit(); // the frame's corners are rounded
        c.clipRect(area.left + edge, area.top + edge, area.right - edge, area.bottom - edge);
        float aw = b.art.getWidth();
        float ah = b.art.getHeight();
        if (b.own) {
            // Covers the block. When it's cut at the top and bottom, more is kept of the top: that's where faces are.
            float k = Math.max(area.width() / aw, area.height() / ah);
            float x = area.centerX() - aw * k / 2;
            float y = area.top - (ah * k - area.height()) * 0.25f;
            tmp.set(x, y, x + aw * k, y + ah * k);
            c.drawBitmap(b.art, null, tmp, smooth);
        } else {
            // A small portrait: on the right in whole pixels, on its own background colour.
            text.rect(c, area.left, area.top, area.right, area.bottom, portraitColors.get(b.hero.id));
            int k = (int) Math.ceil(Math.min(area.height(), area.width() * 0.6f) / ah);
            float x = Math.round(area.right - aw * k - 4 * text.unit());
            float y = Math.round(Math.min(area.top, area.bottom - ah * k));
            if (ah * k < area.height()) {
                y = Math.round(area.bottom - ah * k);
            }
            tmp.set(x, y, x + aw * k, y + ah * k);
            c.drawBitmap(b.art, null, tmp, pixels);
        }
        text.rect(c, area.left, area.top, area.right, area.bottom, 0x59000000);
        c.restore();
        text.frame(c, area);
    }

    // ---------------------------------------------------------------- moving Psynergy around

    private void lift() {
        if (page != PAGE_ARRANGE || touched == null || touched.action != T_ITEM || dragging) {
            return;
        }
        lifted = touched.arg;
        liftedWidth = touched.rect.width();
        liftedHeight = touched.rect.height();
        liftedSize = touched.size;
        press.clear();
        if (listener != null) {
            listener.onPress(); // felt when it comes loose
        }
        invalidate();
    }

    /** Moves the lifted one to the place under the finger. */
    private void dropIn(HeroBlock b) {
        float gap = 6 * dp;
        int col = (int) Math.floor((fingerX - b.left + gap / 2) / (b.cellW + gap));
        int line = (int) Math.floor((fingerY - b.top - b.gridTop + gap / 2) / (b.cellH + gap));
        int last = b.items.size() - 1;
        int to = Math.max(0, line) * b.cols + Math.max(0, Math.min(b.cols - 1, col));
        to = line < 0 ? 0 : Math.min(last, to);
        int id = lifted & 0xFFFF;
        if (b.items.indexOf(id) >= 0 && b.items.indexOf(id) != to) {
            look.move(b.hero.id, b.hero.fieldPsynergy, id, to);
            b.items = look.abilities(b.hero.id, b.hero.fieldPsynergy);
        }
    }

    /** With the finger near the top or bottom, the list moves along. */
    private void scrollWhileMoving() {
        float edge = 36 * dp;
        float over = fingerY < listTop + edge ? fingerY - listTop - edge
                : (fingerY > listBottom - edge ? fingerY - listBottom + edge : 0);
        if (over != 0) {
            scrollY += Math.max(-edge, Math.min(edge, over)) * 0.25f;
            postInvalidateOnAnimation();
        }
    }

    private void putDown() {
        removeCallbacks(longPress);
        if (lifted != 0) {
            lifted = 0;
            lookChanged();
        }
    }

    private void lookChanged() {
        invalidate();
        if (listener != null) {
            listener.onAction(A_LOOK, 0);
        }
    }

    private void changeLook(int what) {
        if (what == LOOK_ICONS) {
            look.icons = !look.icons;
        } else if (what == LOOK_SPRITES) {
            look.sprites = !look.sprites;
        } else if (what == LOOK_ART) {
            look.art = (look.art + 1) % CastLook.ART_LABELS.length;
        } else {
            long now = System.currentTimeMillis();
            if (confirmSlot != CONFIRM_RESET || now >= confirmUntil) {
                confirmSlot = CONFIRM_RESET;
                confirmUntil = now + 2500;
                postDelayed(this::invalidate, 2600);
                invalidate();
                return;
            }
            look.resetOrder();
        }
        confirmSlot = -1;
        lookChanged();
    }

    private void moveHero(int id, int by) {
        List<Integer> party = new ArrayList<>();
        if (state != null) {
            for (GameState.Fighter f : state.party) {
                if (f.fieldPsynergy.length > 0) {
                    party.add(f.id);
                }
            }
        }
        look.moveHero(party, id, by);
        lookChanged();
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

        text.rect(c, area.left, area.top, area.right, area.bottom, WorldMap.OUTSIDE_COLOR);
        if (worldImage == null && closeUp == null) {
            text.window(c, area, GameLook.NORMAL);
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
        c.save();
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
        c.restore(); // names may stick out over the edge of the world
        float px = ox + mapX * scale;
        float py = oy + mapY * scale;
        boolean near = scale >= camera.closeScale() * 0.5f;
        drawPlaces(c, area, ox, oy, scale, near, px, py);
        drawParty(c, px, py);
        c.restore();
        text.frame(c, area);
        if (!camera.follow) {
            Btn find = new Btn(T_FIND, 0, "Find me", null, 1);
            find.rect.set(area.right - 112 * dp, area.bottom - 52 * dp, area.right - 12 * dp, area.bottom - 12 * dp);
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
        java.util.Set<String> shown = new java.util.HashSet<>();
        for (int i : order) {
            float x = ox + places[i].x * 8 * scale;
            float y = oy + places[i].y * 8 * scale;
            float tw = text.measureText(places[i].name);
            if (!area.contains(x, y) || shown.contains(places[i].name)) {
                continue;
            }
            float th = text.height();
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
                    text.setColor(TEXT);
                    text.drawOutlined(c, places[i].name, spot[0], spot[1] + th * 7 / 8);
                    break;
                }
            }
        }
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
            fill.setColor(pass == 0 ? 0xFFFFFFFF : 0xFFE5533D);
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
                "Widescreen fills the space around the game. No slowdown keeps big spells smooth."
                        + (pictureInfo.isEmpty() ? "" : " " + pictureInfo + "."),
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
        // One size for the whole row: the biggest that fits all of its labels.
        float size = 16;
        for (Btn b : r) {
            size = Math.min(size, fitText(b.label, size, bw - 12 * text.unit()));
        }
        for (Btn b : r) {
            b.size = size;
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
            if (!b.inList && !b.drawn) {
                drawButton(c, b);
            }
        }
        text.setTextAlign(Paint.Align.LEFT);
    }

    private void drawButton(Canvas c, Btn b) {
        // The styles have the same order: normal, chosen, warning, disabled.
        int style = b.off ? 3 : b.style;
        android.graphics.RectF face = text.button(c, b.rect, style,
                press.depth(b.action, b.arg, SystemClock.uptimeMillis()));
        int textColor = style == 3 ? TEXT_3 : (b.style == 2 ? YELLOW : TEXT);
        float edge = 6 * text.unit();
        float inner = face.width() - 2 * edge;
        if (b.square && b.icon != null) {
            float room = Math.min(inner, face.height() - 2 * edge);
            float is = Math.max(1, (int) (room / PsynergyIcons.SIZE)) * PsynergyIcons.SIZE;
            text.picture(c, b.icon, face.centerX() - is / 2, face.centerY() - is / 2, is, b.off ? 0x60 : 0xFF);
        } else if (b.square) {
            // No picture for this one: its name, a word on each line.
            String[] words = b.label.split(" ");
            float fit = 12;
            for (String word : words) {
                fit = Math.min(fit, fitText(word, fit, inner));
            }
            text.setTextSize(fit * dp);
            text.setColor(textColor);
            text.setTextAlign(Paint.Align.CENTER);
            for (int i = 0; i < words.length; i++) {
                text.draw(c, words[i], face.centerX(),
                        text.centered(face.centerY() + (i - (words.length - 1) / 2f) * 15 * dp));
            }
            text.setTextAlign(Paint.Align.LEFT);
        } else if (b.icon != null) {
            // Like the game's own list: the picture in front, the name after it.
            text.setTextSize(b.size * dp);
            float is = text.iconSize();
            fitText(b.label, b.size, inner - is - 4 * dp);
            // A long name closes up the gaps rather than touching the edge.
            float spare = Math.max(0, face.width() - 2 * edge - is - text.measureText(b.label));
            float left = face.left + edge + Math.min(2 * dp, spare / 4);
            text.icon(c, b.icon, left, face.centerY() - is / 2);
            text.setColor(textColor);
            text.draw(c, b.label, left + is + Math.min(4 * dp, spare / 3), text.centered(face.centerY()));
        } else if (b.sub == null) {
            fitText(b.label, b.size, inner);
            text.setColor(textColor);
            text.setTextAlign(Paint.Align.CENTER);
            text.draw(c, b.label, face.centerX(), text.centered(face.centerY()));
            text.setTextAlign(Paint.Align.LEFT);
        } else {
            float left = face.left + edge + 2 * dp;
            fitText(b.label, 13, inner - 4 * dp);
            text.setColor(textColor);
            text.draw(c, b.label, left, face.centerY() - 2 * dp);
            fitText(b.sub, 12, inner - 4 * dp);
            text.setColor(b.dimSub ? TEXT_3 : (b.style == 1 ? TEXT : YELLOW));
            text.draw(c, b.sub, left, face.centerY() + text.height() + 1 * dp);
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
                text.draw(c, line.toString(), left, y);
                y += lineHeight;
                line = new StringBuilder(word);
            } else {
                line = new StringBuilder(trial);
            }
        }
        if (line.length() > 0) {
            text.draw(c, line.toString(), left, y);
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
        text.window(c, tmp, GameLook.NORMAL);
        float p = 12 * dp;
        float line = Math.max(14 * dp, h / 6.2f);
        float ty = y + (h < 84 * dp ? 8 * dp : p) + line * 0.75f;

        text.setTextSize(Math.min(16 * dp, line * 0.95f));
        text.setColor(nameColor(f));
        text.draw(c, f.name, x + p, ty);
        text.setTextAlign(Paint.Align.RIGHT);
        if (f.down()) {
            text.setColor(RED);
            text.draw(c, "Down", x + w - p, ty);
        } else {
            text.setColor(TEXT_2);
            text.draw(c, "Lv " + f.level, x + w - p, ty);
        }
        text.setTextAlign(Paint.Align.LEFT);

        if (h < 84 * dp) { // more than four in the party: only room for both side by side
            float half = (w - 2 * p - 12 * dp) / 2;
            float right = x + w - p;
            float at = ty + 7 * dp;
            bar(c, x + p, at, half, 6 * dp, f.hp, f.maxHp);
            small(c, "HP", f.hp + "/" + f.maxHp, x + p, x + p + half, at + 17 * dp);
            bar(c, right - half, at, half, 6 * dp, f.pp, f.maxPp);
            small(c, "PP", f.pp + "/" + f.maxPp, right - half, right, at + 17 * dp);
            return;
        }
        float by = ty + line * 0.45f;
        bar(c, x + p, by, w - 2 * p, 7 * dp, f.hp, f.maxHp);
        small(c, "HP", f.hp + "/" + f.maxHp, x + p, x + w - p, by + 7 * dp + line * 0.75f);
        by += 7 * dp + line;
        bar(c, x + p, by, w - 2 * p, 7 * dp, f.pp, f.maxPp);
        small(c, "PP", f.pp + "/" + f.maxPp, x + p, x + w - p, by + 7 * dp + line * 0.75f);

        float dy = by + 7 * dp + line * 1.7f;
        if (dy < y + h - 5 * text.unit()) {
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
                text.draw(c, label, dx + 13 * dp, dy);
            }
        }
    }

    private GameState.Fighter openEnemy() {
        if (state != null && state.inBattle && page == PAGE_MAIN && enemyInfo) {
            for (GameState.Fighter f : state.enemies) {
                if (f.id == openEnemy) {
                    return f;
                }
            }
        }
        return null;
    }

    private void drawBattle(Canvas c, GameState s, float left, float right, float top, float bottom) {
        GameState.Fighter open = openEnemy();
        battleScrolls = false;
        partyMax = 0;
        if (open != null) {
            drawEnemy(c, s, open, left, right, top, bottom);
            return;
        }
        text.setTextSize(14 * dp);
        text.setColor(TEXT_2);
        text.draw(c, "Turn order", left, top + 14 * dp);
        String chip = s.locked ? "Locked in" : "Predicted";
        int chipColor = s.locked ? GREEN : YELLOW;
        text.setTextSize(12 * dp);
        text.setColor(chipColor);
        text.setTextAlign(Paint.Align.RIGHT);
        text.draw(c, chip, right, top + 14 * dp);
        text.setTextAlign(Paint.Align.LEFT);

        float y = top + 28 * dp;
        float gap = 6 * dp;
        // One row, to leave room for the enemies. More than four slide, and the next one peeks in to show it.
        int cols = Math.max(2, Math.min(4, s.party.size()));
        boolean slides = s.party.size() > cols;
        float cw = slides ? (right - left - cols * gap) / (cols + 0.3f) : (right - left - (cols - 1) * gap) / cols;
        float ph = (cols > 2 ? 70 : 58) * dp; // narrow ones have the agility on a line of its own
        partyMax = slides ? s.party.size() * (cw + gap) - gap - (right - left) : 0;
        partyArea.set(left, y, right, y + ph);
        slideParty();
        c.save();
        c.clipRect(left - 2 * dp, y - 2 * dp, right + 2 * dp, y + ph + 5 * dp);
        for (int i = 0; i < s.party.size(); i++) {
            float x = left + i * (cw + gap) - partyX;
            if (x < right && x + cw > left) {
                drawBattleCard(c, s.party.get(i), x, y, cw, ph);
            }
        }
        c.restore();
        y += ph + gap + 4 * dp;
        if (slides) {
            float room = right - left;
            float thumbW = room * room / (room + partyMax);
            float thumbX = left + (room - thumbW) * (partyX / partyMax);
            text.rect(c, thumbX, y - 2 * dp, thumbX + thumbW, y + dp, text.highlight());
            y += 7 * dp;
        }

        if (!enemyInfo) {
            centerText(c, "Enemy info hidden", (left + right) / 2, Math.min(bottom, y + 30 * dp), 14, TEXT_2);
            return;
        }
        int n = s.enemies.size();
        if (n == 0) {
            return;
        }
        // Always one below the other, as they stand from left to right.
        float space = bottom - y;
        if (n > 3) {
            gap = 4 * dp;
        }
        float eh = Math.max(34 * dp, Math.min(76 * dp, (space - (n - 1) * gap) / n));
        float content = n * eh + (n - 1) * gap;
        battleScrolls = content > space + 1;
        listTop = y;
        listBottom = bottom;
        scrollY = battleScrolls ? Math.max(0, Math.min(content - space, scrollY)) : 0;
        c.save();
        c.clipRect(left - 4 * dp, y, right + 9 * dp, bottom + 2);
        for (int i = 0; i < n; i++) {
            drawEnemyCard(c, s.enemies.get(i), left, y - scrollY + i * (eh + gap), right - left, eh);
        }
        c.restore();
        if (battleScrolls) {
            float thumbH = Math.max(24 * dp, space * space / content);
            float thumbY = y + (space - thumbH) * (scrollY / (content - space));
            text.rect(c, right + 6 * dp, thumbY, right + 9 * dp, thumbY + thumbH, text.highlight());
        }
    }

    /** Keeps the party's row within its ends, and lets it glide to a stop after a flick. */
    private void slideParty() {
        long now = SystemClock.uptimeMillis();
        if (partySpeed != 0 && !onParty) {
            float time = Math.min(50, now - partyTime);
            partyX += partySpeed * time;
            partySpeed *= (float) Math.exp(-time / 200);
            if (Math.abs(partySpeed) < 0.03f * dp || partyX <= 0 || partyX >= partyMax) {
                partySpeed = 0;
            } else {
                invalidate();
            }
            partyTime = now;
        }
        partyX = Math.max(0, Math.min(partyMax, partyX));
    }

    /** Sliding the party sideways in a battle. True if the touch belongs to that row. */
    private boolean partyTouch(MotionEvent e) {
        int action = e.getActionMasked();
        float x = e.getX();
        long now = SystemClock.uptimeMillis();
        if (action == MotionEvent.ACTION_DOWN) {
            onParty = page == PAGE_MAIN && state != null && state.inBattle && partyMax > 0
                    && partyArea.contains(x, e.getY());
            partyMoved = false;
            if (onParty) {
                partySpeed = 0;
                fingerX = x;
                partyTime = now;
            }
            return onParty;
        }
        if (!onParty) {
            return false;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (!partyMoved && Math.abs(x - fingerX) < 6 * dp) {
                return true;
            }
            float by = fingerX - x;
            partyMoved = true;
            partyX = Math.max(0, Math.min(partyMax, partyX + by));
            float time = Math.max(1, now - partyTime);
            partySpeed += (by / time - partySpeed) * Math.min(1, time / 40);
            fingerX = x;
            partyTime = now;
            invalidate();
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            onParty = false;
            if (action == MotionEvent.ACTION_CANCEL || now - partyTime > 60) {
                partySpeed = 0; // it was held still before being let go
            }
            partyTime = now;
            invalidate();
        }
        return true;
    }

    /** An enemy as a button that opens everything about it. */
    private void drawEnemyCard(Canvas c, GameState.Fighter f, float x, float y, float w, float h) {
        Btn b = new Btn(T_ENEMY, f.id, f.name, null, 0);
        b.drawn = true;
        b.inList = battleScrolls;
        b.rect.set(x, y, x + w, y + h);
        buttons.add(b);
        boolean dim = f.acted || f.down();
        float depth = press.depth(b.action, b.arg, SystemClock.uptimeMillis());
        android.graphics.RectF face = text.button(c, b.rect, f.current ? GameLook.CHOSEN
                : (dim && depth == 0 ? GameLook.DISABLED : GameLook.NORMAL), depth);
        float edge = 6 * text.unit();
        float top = face.top + edge;
        float bottom = face.bottom - edge;
        float left = face.left + edge;
        float right = face.right - edge - 3 * dp;
        float pictureW = Math.min(78 * dp, w * 0.24f);
        drawPicture(c, f, left, top, left + pictureW, bottom);
        left += pictureW + 7 * dp;

        float room = bottom - top;
        float line = top + Math.min(9 * dp, room * 0.26f);
        float r = Math.min(8 * dp, room * 0.24f);
        tmp.set(left, line - r, left + 2 * r, line + r);
        text.inset(c, tmp);
        text.setTextSize(12 * dp);
        text.setColor(f.turn > 0 ? RED : TEXT_3);
        text.setTextAlign(Paint.Align.CENTER);
        text.draw(c, f.turn > 0 ? String.valueOf(f.turn) : "–", left + r, text.centered(line));
        text.setTextAlign(Paint.Align.LEFT);

        // The name first; then as much of the numbers as fits.
        float nameLeft = left + 2 * r + 6 * dp;
        fitText(f.name, 14, right - nameLeft);
        float nameRight = nameLeft + text.measureText(f.name) + 8 * dp;
        text.setColor(dim ? TEXT_3 : TEXT);
        text.draw(c, f.name, nameLeft, text.centered(line));
        text.setTextSize(12 * dp);
        text.setColor(TEXT_2);
        String hp = "HP " + f.hp + "/" + f.maxHp;
        float numbersLeft = right;
        for (String numbers : new String[] {"AGL " + f.agl + "  " + hp, hp, String.valueOf(f.hp)}) {
            float x0 = right - text.measureText(numbers);
            if (x0 >= nameRight) {
                text.draw(c, numbers, x0, text.centered(line));
                numbersLeft = x0;
                break;
            }
        }
        float by = line + r + Math.min(5 * dp, room * 0.08f);
        bar(c, left, by, right - left, 7 * dp, f.hp, f.maxHp);

        float chipY = by + 9 * dp;
        if (chipY + 9 * dp > bottom + 3 * dp) {
            // No line left for them: beside the name
            chipY = text.centered(line) - 10 * dp;
            left = nameRight + 4 * dp;
            right = numbersLeft - 6 * dp;
        }
        if (f.down()) {
            chip(c, "Down", RED, left, chipY);
            return;
        }
        text.setTextSize(11 * dp);
        if (f.weakElement >= 0 && left + text.measureText("Weak to " + GameState.ELEMENTS[f.weakElement]) <= right) {
            left = chip(c, "Weak to " + GameState.ELEMENTS[f.weakElement], ELEMENT_COLORS[f.weakElement], left, chipY);
        }
        for (GameState.Effect e : f.effects) {
            text.setTextSize(11 * dp);
            if (left + text.measureText(e.label) > right) {
                break;
            }
            left = chip(c, e.label, e.good ? GREEN : YELLOW, left, chipY);
        }
    }

    /** The enemy as big as fits, standing in the middle of the area. */
    private void drawPicture(Canvas c, GameState.Fighter f, float left, float top, float right, float bottom) {
        if (f.picture == null) {
            return;
        }
        Bitmap b = enemyPictures.get(f.picture);
        if (b == null) {
            if (enemyPictures.size() > 20) {
                enemyPictures.clear();
            }
            b = Bitmap.createBitmap(f.picture.pixels, f.picture.width, f.picture.height, Bitmap.Config.ARGB_8888);
            enemyPictures.put(f.picture, b);
        }
        float k = Math.min((right - left) / b.getWidth(), (bottom - top) / b.getHeight());
        k = Math.min(k, 2.2f * dp); // a rat needn't look like a giant
        k = k >= 1 ? (float) Math.floor(k * 2) / 2 : k;
        float w = b.getWidth() * k;
        float h = b.getHeight() * k;
        float x = Math.round((left + right - w) / 2);
        float y = Math.round((top + bottom - h) / 2);
        tmp.set(x, y, x + w, y + h);
        c.drawBitmap(b, null, tmp, pixels);
    }

    /** Everything about one enemy, in place of the overview. */
    private void drawEnemy(Canvas c, GameState s, GameState.Fighter f, float left, float right, float top,
                           float bottom) {
        float bh = 38 * dp;
        List<Btn> bar = row(new Btn(T_ENEMY, 0, "Back", null, 0));
        int n = s.enemies.size();
        int at = s.enemies.indexOf(f);
        if (n > 1) {
            bar.add(new Btn(T_ENEMY, at > 0 ? s.enemies.get(at - 1).id : -1, "Left", null, at > 0 ? 0 : 3));
            bar.add(new Btn(T_ENEMY, at < n - 1 ? s.enemies.get(at + 1).id : -2, "Right", null, at < n - 1 ? 0 : 3));
        }
        layoutRow(bar, left, right, top, bh);
        listTop = top + bh + 8 * dp;
        listBottom = bottom;
        scrollY = Math.max(0, Math.min(Math.max(0, enemyHeight - (listBottom - listTop)), scrollY));
        c.save();
        c.clipRect(left - 4 * dp, listTop, right + 9 * dp, listBottom);
        float y = listTop - scrollY;
        float start = y;

        // Who it is
        float boxH = 104 * dp;
        float boxW = Math.min(126 * dp, (right - left) * 0.3f);
        tmp.set(left, y, left + boxW, y + boxH);
        text.window(c, tmp, GameLook.NORMAL);
        float in = 7 * text.unit();
        drawPicture(c, f, left + in, y + in, left + boxW - in, y + boxH - in);
        float x = left + boxW + 10 * dp;
        text.setTextSize(16 * dp);
        text.setColor(f.down() ? RED : TEXT);
        text.draw(c, f.name, x, y + 14 * dp);
        text.setTextSize(12 * dp);
        text.setColor(TEXT_2);
        text.setTextAlign(Paint.Align.RIGHT);
        text.draw(c, "Level " + f.level, right, y + 14 * dp);
        text.setTextAlign(Paint.Align.LEFT);
        bar(c, x, y + 23 * dp, right - x, 7 * dp, f.hp, f.maxHp);
        small(c, "HP", f.hp + "/" + f.maxHp, x, right, y + 43 * dp);
        float half = (right - x - 14 * dp) / 2;
        float second = x + half + 14 * dp;
        float line = 15 * dp;
        float ty = y + 61 * dp;
        stat(c, "PP", f.pp + "/" + f.maxPp, 0, x, half, ty);
        stat(c, "Attack", String.valueOf(f.atk), f.atk - f.baseAtk, second, half, ty);
        stat(c, "Agility", String.valueOf(f.agl), f.agl - f.baseAgl, x, half, ty + line);
        stat(c, "Defense", String.valueOf(f.def), f.def - f.baseDef, second, half, ty + line);
        stat(c, "Luck", String.valueOf(f.luck), 0, x, half, ty + 2 * line);
        stat(c, "Turns a round", String.valueOf(f.turns), 0, second, half, ty + 2 * line);
        y += boxH + 8 * dp;

        // The elements side by side
        float gap = 6 * dp;
        float ew = (right - left - 3 * gap) / 4;
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        int highs = 0;
        for (int v : f.resist) {
            low = Math.min(low, v);
            highs = v > high ? 1 : (v == high ? highs + 1 : highs);
            high = Math.max(high, v);
        }
        float eh = 66 * dp;
        for (int e = 0; e < 4; e++) {
            float ex = left + e * (ew + gap);
            tmp.set(ex, y, ex + ew, y + eh);
            text.window(c, tmp, GameLook.NORMAL);
            float inside = ex + 8 * text.unit();
            float to = ex + ew - 8 * text.unit();
            String name = GameState.ELEMENTS[e];
            text.setTextSize(13 * dp);
            text.setColor(ELEMENT_COLORS[e]);
            text.draw(c, Character.toUpperCase(name.charAt(0)) + name.substring(1), inside, y + 20 * dp);
            text.setTextSize(11 * dp);
            text.setColor(TEXT_2);
            text.draw(c, "Power", inside, y + 37 * dp);
            text.draw(c, "Resist", inside, y + 53 * dp);
            text.setTextAlign(Paint.Align.RIGHT);
            text.draw(c, String.valueOf(f.power[e]), to, y + 37 * dp);
            // Green = hits hardest, red = hits least
            text.setColor(low == high ? TEXT : (f.resist[e] == low ? GREEN : (f.resist[e] == high && highs == 1 ? RED : TEXT)));
            text.draw(c, String.valueOf(f.resist[e]), to, y + 53 * dp);
            text.setTextAlign(Paint.Align.LEFT);
        }
        y += eh + 17 * dp;

        // What's at work on it
        text.setTextSize(13 * dp);
        text.setColor(TEXT);
        text.draw(c, "Effects", left, y);
        float indent = left + 78 * dp;
        if (f.effects.isEmpty() || f.down()) {
            text.setTextSize(12 * dp);
            text.setColor(TEXT_2);
            text.draw(c, "None", indent, y);
            y += 17 * dp;
        }
        for (GameState.Effect e : f.effects) {
            if (f.down()) {
                break;
            }
            String label = e.label;
            if (label.startsWith("Resistance") && f.resistChange != 0) {
                label += " by " + Math.abs(f.resistChange);
            }
            text.setTextSize(12 * dp);
            text.setColor(e.good ? GREEN : YELLOW);
            text.draw(c, label, indent, y);
            if (e.rounds > 0) {
                text.setColor(TEXT_2);
                text.setTextAlign(Paint.Align.RIGHT);
                boolean death = label.startsWith("Spirit");
                text.draw(c, (death ? "falls in " : "up to ") + e.rounds + (e.rounds == 1 ? " round" : " rounds")
                        + (death ? "" : " left"), right, y);
                text.setTextAlign(Paint.Align.LEFT);
            }
            y += 17 * dp;
        }
        if (f.hpBack > 0 || f.ppBack > 0) {
            String back = (f.hpBack > 0 ? f.hpBack + " HP" : "") + (f.hpBack > 0 && f.ppBack > 0 ? " and " : "")
                    + (f.ppBack > 0 ? f.ppBack + " PP" : "");
            y = fact(c, "Recovers", back + " each round", left, indent, right, y);
        }
        if (f.book != null && !f.book.moves.isEmpty()) {
            y = fact(c, "Moves", String.join(", ", f.book.moves), left, indent, right, y);
        }
        if (!f.carries.isEmpty()) {
            y = fact(c, "Carries", f.carries, left, indent, right, y);
        }
        if (f.book != null) {
            String gives = f.book.exp + " EXP, " + f.book.coins + " coins";
            if (f.book.drop != null) {
                gives += (f.book.alwaysDrops ? ", drops " : ", may drop ") + f.book.drop;
            }
            y = fact(c, "Gives", gives, left, indent, right, y);
        }
        enemyHeight = y - start;
        c.restore();
        float trackH = listBottom - listTop;
        if (enemyHeight > trackH) {
            float thumbH = Math.max(24 * dp, trackH * trackH / enemyHeight);
            float thumbY = listTop + (trackH - thumbH) * Math.min(1, scrollY / (enemyHeight - trackH));
            text.rect(c, right + 6 * dp, thumbY, right + 9 * dp, thumbY + thumbH, text.highlight());
        }
    }

    private void stat(Canvas c, String label, String value, int change, float x, float w, float y) {
        text.setTextSize(11 * dp);
        text.setColor(TEXT_2);
        text.draw(c, label, x, y);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setColor(change == 0 ? TEXT : (change > 0 ? RED : GREEN)); // good or bad for the player
        text.draw(c, value + (change == 0 ? "" : (change > 0 ? " (+" : " (") + change + ")"), x + w, y);
        text.setTextAlign(Paint.Align.LEFT);
    }

    /** A heading with text beside it. Returns the y for the next one. */
    private float fact(Canvas c, String label, String value, float left, float indent, float right, float y) {
        text.setTextSize(13 * dp);
        text.setColor(TEXT);
        text.draw(c, label, left, y);
        text.setTextSize(12 * dp);
        text.setColor(TEXT_2);
        return wrapText(c, value, indent, right, y, 15 * dp) + 17 * dp;
    }

    private void drawBattleCard(Canvas c, GameState.Fighter f, float x, float y, float w, float h) {
        tmp.set(x, y, x + w, y + h);
        text.window(c, tmp, f.current ? GameLook.CHOSEN : (f.acted || f.down() || f.reserve ? GameLook.DISABLED : GameLook.NORMAL));
        String agility = f.reserve ? "Reserve" : "AGL " + f.agl;
        float p = 9 * dp;
        float r = 9 * dp;
        float cx = x + p + r;
        float cy = y + p + r;
        tmp.set(cx - r, cy - r, cx + r, cy + r);
        text.inset(c, tmp);
        text.setTextSize(12 * dp);
        text.setColor(f.turn > 0 ? YELLOW : TEXT_3);
        text.setTextAlign(Paint.Align.CENTER);
        text.draw(c, f.turn > 0 ? String.valueOf(f.turn) : "–", cx, text.centered(cy));
        text.setTextAlign(Paint.Align.LEFT);

        text.setTextSize(14 * dp);
        text.setColor(f.acted || f.down() ? TEXT_3 : nameColor(f));
        float nameLeft = cx + r + 6 * dp;
        fitText(f.name, 14, x + w - p - nameLeft);
        text.draw(c, f.name, nameLeft, text.centered(cy));
        float nameRight = nameLeft + text.measureText(f.name);

        text.setTextSize(12 * dp);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setColor(TEXT_2);
        boolean beside = nameRight + 6 * dp + text.measureText("AGL 888") < x + w - p;
        if (beside) {
            text.draw(c, agility, x + w - p, text.centered(cy));
        }
        text.setTextAlign(Paint.Align.LEFT);

        float inside = y + h - 6 * text.unit(); // where the frame begins
        float by = Math.min(cy + r + 5 * dp, inside - 6 * dp);
        bar(c, x + p, by, w - 2 * p, 6 * dp, f.hp, f.maxHp);

        float chipY = by + 10 * dp;
        float chipX = x + p;
        if (chipY + 10 * dp < inside + 2 * dp) {
            text.setTextSize(11 * dp);
            text.setColor(TEXT_2);
            String hp = f.down() ? "Down" : "HP " + f.hp + "/" + f.maxHp;
            fitText(hp, 11, w - 2 * p);
            text.draw(c, hp, chipX, chipY + 9 * dp);
            if (!beside) {
                text.setTextSize(11 * dp);
                text.draw(c, agility, chipX, chipY + 22 * dp);
            }
        }
    }

    private float chip(Canvas c, String label, int color, float x, float y) {
        text.setTextSize(11 * dp);
        text.setColor(color);
        text.draw(c, label, x, y + 10 * dp);
        return x + text.measureText(label) + 10 * dp;
    }

    private void bar(Canvas c, float x, float y, float w, float h, int v, int max) {
        text.meter(c, x, y, w, h, v, max);
    }

    private void small(Canvas c, String label, String value, float left, float right, float y) {
        text.setTextSize(11 * dp);
        text.setColor(TEXT_2);
        text.draw(c, label, left, y);
        text.setTextAlign(Paint.Align.RIGHT);
        text.draw(c, value, right, y);
        text.setTextAlign(Paint.Align.LEFT);
    }

    private void centerText(Canvas c, String s, float x, float y, int sizeDp, int color) {
        text.setTextSize(sizeDp * dp);
        text.setColor(color);
        text.setTextAlign(Paint.Align.CENTER);
        text.draw(c, s, x, y);
        text.setTextAlign(Paint.Align.LEFT);
    }

    /** Names turn yellow when someone is getting weak, and red when they're about to fall. */
    private static int nameColor(GameState.Fighter f) {
        float r = f.maxHp > 0 ? f.hp / (float) f.maxHp : 1;
        return r > 0.5f ? TEXT : (r > 0.25f ? YELLOW : RED);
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
        if (partyTouch(e) || mapTouch(e)) {
            return true;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touched = hit(x, y);
                downY = y;
                downScroll = scrollY;
                dragging = false;
                fingerX = x;
                fingerY = y;
                if (touched != null && touched.action == T_ITEM) {
                    postDelayed(longPress, 260);
                }
                if (touched != null && touched.inList) {
                    postDelayed(latePress, 70); // it could be the start of scrolling
                } else {
                    pressTouched();
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (lifted != 0) {
                    fingerX = x;
                    fingerY = y;
                    invalidate();
                    return true;
                }
                if (listVisible() && downY >= listTop && downY <= listBottom
                        && (dragging || Math.abs(y - downY) > 8 * dp)) {
                    dragging = true;
                    removeCallbacks(longPress);
                    letGo();
                    scrollY = downScroll - (y - downY);
                    invalidate();
                } else if (touched != null && press.held() && !onTouched(x, y)) {
                    press.up(SystemClock.uptimeMillis()); // slid off it: nothing happens on release
                    invalidate();
                } else if (touched != null && !press.held() && !touched.inList && onTouched(x, y)) {
                    pressTouched(); // and back again
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (lifted != 0) {
                    putDown();
                    letGo();
                    return true;
                }
                removeCallbacks(longPress);
                if (!dragging && touched != null && onTouched(x, y)) {
                    if (!press.held()) {
                        pressTouched(); // a tap quicker than the wait above
                    }
                    Btn b = hit(x, y);
                    letGo();
                    performClick();
                    handle(b);
                }
                letGo();
                dragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                putDown();
                letGo();
                dragging = false;
                return true;
            default:
                return true;
        }
    }

    /** True if the finger is on the button it first touched. */
    private boolean onTouched(float x, float y) {
        Btn b = hit(x, y);
        return b != null && b.action == touched.action && b.arg == touched.arg;
    }

    private void pressTouched() {
        removeCallbacks(latePress);
        if (touched == null || touched.style == 3) {
            return;
        }
        press.down(touched.action, touched.arg, SystemClock.uptimeMillis());
        if (listener != null) {
            listener.onPress();
        }
        invalidate();
    }

    private void letGo() {
        removeCallbacks(latePress);
        touched = null;
        press.up(SystemClock.uptimeMillis());
        invalidate();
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
        if (b.action == T_ENEMY) {
            openEnemy = b.arg;
            scrollY = 0;
            invalidate();
            return;
        }
        if (b.action == T_ITEM) {
            look.toggleHidden(b.arg >>> 16, b.arg & 0xFFFF);
            lookChanged();
            return;
        }
        if (b.action == T_LOOK) {
            changeLook(b.arg);
            return;
        }
        if (b.action == T_HERO_UP || b.action == T_HERO_DOWN) {
            moveHero(b.arg, b.action == T_HERO_UP ? -1 : 1);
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
        return (page == PAGE_CONTROLS && ctlSelected == NO_BUTTON) || page == PAGE_PSYNERGY
                || page == PAGE_ARRANGE || page == PAGE_GAMES || openEnemy() != null
                || page == PAGE_MAIN && battleScrolls && state != null && state.inBattle;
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

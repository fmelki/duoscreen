package com.fmelki.duoscreen;

/**
 * Follows the party on the world map and draws it for the second screen. Runs on the emulation thread; the
 * pictures come from the player's own ROM.
 */
final class WorldMap {
    static final int SIZE = 1024;           // the whole-world picture; one pixel covers 8x8 map pixels
    static final int VIEW_W = 360;          // the detailed picture
    static final int VIEW_H = 270;
    /** The part of the world picture the seas and continents fill. Side areas are stored outside it. */
    static final int LEFT = 280;
    static final int TOP = 124;
    static final int RIGHT = 974;
    static final int BOTTOM = 860;
    /** Where spots without a climate are still sea around the main map, in cells of 16x16 map pixels. */
    private static final int SEA_LEFT = 140;
    private static final int SEA_RIGHT = 440;
    private static final int SEA_TOP = 110;
    private static final int SEA_BOTTOM = 390;
    static final int OUTSIDE_COLOR = 0xFF10204A;
    /** Which area the game is in; it keeps its world value during battles and menus. */
    private static final int AREA = 0x0200043A;

    static final class Place {
        final int x;
        final int y;
        final String name;

        Place(int x, int y, String name) {
            this.x = x;
            this.y = y;
            this.name = name;
        }
    }

    /** Where the entrances are, in world-picture pixels, from the game's own list of doorways. */
    static final Place[] LOST_AGE = {
        new Place(634, 521, "Daila"), new Place(634, 538, "Kandorean Temple"),
        new Place(651, 522, "Shrine of the Sea God"), new Place(637, 555, "Dehkan Plateau"),
        new Place(661, 560, "Dehkan Plateau"), new Place(665, 565, "East Indra Shore"),
        new Place(636, 602, "Madra"), new Place(642, 592, "Madra Drawbridge"),
        new Place(651, 587, "Osenia Cliffs"), new Place(695, 668, "Mikasalla"), new Place(754, 654, "Garoh"),
        new Place(742, 631, "Air's Rock"), new Place(686, 622, "Yampi Desert"),
        new Place(734, 596, "Yampi Desert"), new Place(744, 608, "Yampi Desert"), new Place(727, 588, "Alhafra"),
        new Place(580, 596, "Gondowan Cliffs"), new Place(572, 564, "Naribwe"),
        new Place(575, 526, "Kibombo Mountains"), new Place(566, 518, "Kibombo Mountains"),
        new Place(578, 497, "Kibombo"), new Place(597, 520, "West Indra Islet"),
        new Place(798, 723, "E Tundaria Islet"), new Place(733, 503, "N Osenia Islet"),
        new Place(730, 417, "SE Angara Islet"), new Place(843, 468, "Sea of Time Islet"),
        new Place(808, 607, "Yallam"), new Place(792, 644, "Taopo Swamp"), new Place(905, 526, "Apojii Islands"),
        new Place(891, 546, "Aqua Rock"), new Place(836, 379, "Izumo"), new Place(841, 388, "Gaia Rock"),
        new Place(681, 393, "Champa"), new Place(700, 382, "Ankohl Ruins"), new Place(779, 473, "Sea of Time"),
        new Place(593, 685, "Tundaria Tower"), new Place(365, 632, "SW Atteka Islet"),
        new Place(536, 464, "Gondowan Settlement"), new Place(395, 389, "Hesperia Settlement"),
        new Place(553, 289, "Kalt Island"), new Place(561, 469, "Magma Rock"), new Place(454, 517, "Atteka Inlet"),
        new Place(482, 485, "Contigo"), new Place(455, 458, "Jupiter Lighthouse"),
        new Place(461, 360, "Shaman Village Cave"), new Place(469, 353, "Shaman Village Cave"),
        new Place(479, 346, "Shaman Village"), new Place(560, 366, "Loho"), new Place(558, 232, "Northern Reaches"),
        new Place(566, 76, "Prox"), new Place(564, 55, "Mars Lighthouse"), new Place(725, 638, "Osenia Cavern"),
        new Place(640, 571, "Indra Cavern"), new Place(790, 274, "Treasure Isle"),
        new Place(492, 570, "Atteka Cavern"), new Place(592, 316, "Angara Cavern"),
    };

    static Place[] placesFor(GameProfile game) {
        return game.kind == GameProfile.LOST_AGE ? LOST_AGE : new Place[0];
    }

    interface Host {
        /** On the UI side: where the party is (map pixels) and whether they're out in the world. */
        void moved(boolean outside, int x, int y);

        /** The whole world has been drawn. The array is not touched again. */
        void drawn(int[] world);

        /**
         * A detailed picture with its top left corner at (x, y) in map pixels, `step` of them to each of its own.
         * The array is not touched again.
         */
        void closeUp(int x, int y, int step, int[] view);

        /** The middle and step of the detailed picture the panel needs now, or null. */
        int[] wantedDetail();
    }

    private final Host host;
    private final int[] state = new int[3];
    private final byte[] areaBytes = new byte[2];
    private int worldArea = -1;
    private int hash;
    private int row = -1;                   // next row to draw; -1 when there's nothing to do
    private int[] world;
    private boolean outside;
    private int x;
    private int y;
    private int viewStep;                   // of the last detailed picture; 0 = draw a new one
    private int viewX;
    private int viewY;
    private volatile int[] tidied;

    WorldMap(Host host) {
        this.host = host;
    }

    /** Called about ten times a second. */
    void update() {
        Emulator.nativeReadMem(AREA, areaBytes, 2);
        int area = GameState.u16(areaBytes, 0);
        boolean onScreen = Emulator.nativeWorldState(state);
        if (onScreen) {
            worldArea = area;
            boolean moved = !outside || state[0] != x || state[1] != y;
            x = state[0];
            y = state[1];
            outside = true;
            if (moved) {
                host.moved(true, x, y);
            }
            drawSome();
        } else if (outside && area != worldArea) {
            outside = false; // walked into a town or dungeon; battles and menus keep the area
            viewStep = 0;
            host.moved(false, x, y);
        }
    }

    /** Draws one more strip of the world, if there's any left to do. Called every frame: small steps never hold up the sound. */
    void drawStrip() {
        if (row < 0 || !outside || !Emulator.nativeWorldRow(row, world)) {
            return; // or try this one again next time
        }
        if (++row == 32) {
            row = -1;
            int[] done = world; // finished: a new map gets a new array
            Thread finish = new Thread(() -> {
                boolean told = false;
                for (int i = 0; i < done.length && !told; i++) {
                    told = done[i] >>> 24 != 0xFF;
                }
                if (told) {
                    leaveOutFiller(done);
                } else {
                    tidyEdges(done);
                }
                tidied = done;
                host.drawn(done);
            }, "duoscreen-map");
            finish.setPriority(Thread.MIN_PRIORITY);
            finish.start();
        }
    }

    private void drawSome() {
        if (world == null || state[2] != hash) {
            hash = state[2];
            world = new int[SIZE * SIZE];
            row = 0;
            tidied = null;
            viewStep = 0;
        }
        int[] want = host.wantedDetail();
        if (want == null) {
            return;
        }
        int slack = want[2] * VIEW_W / 12;
        if (viewStep == want[2] && Math.abs(want[0] - viewX) < slack && Math.abs(want[1] - viewY) < slack) {
            return; // the last one still covers what's on the panel
        }
        int[] view = new int[VIEW_W * VIEW_H];
        int left = want[0] - VIEW_W * want[2] / 2;
        int top = want[1] - VIEW_H * want[2] / 2;
        if (Emulator.nativeWorldView(left, top, want[2], VIEW_W, VIEW_H, view)) {
            viewStep = want[2];
            viewX = want[0];
            viewY = want[1];
            hideOutside(view, left, top, want[2]);
            host.closeUp(left, top, want[2], view);
        }
    }

    /** Leaves out whatever the tidied picture of the whole world shows as being beyond its edge. */
    private void hideOutside(int[] view, int left, int top, int step) {
        int[] whole = tidied;
        if (whole == null) {
            return;
        }
        for (int i = 0; i < view.length; i++) {
            int wx = ((left + i % VIEW_W * step) >> 3) & (SIZE - 1);
            int wy = ((top + i / VIEW_W * step) >> 3) & (SIZE - 1);
            if (whole[wy * SIZE + wx] == OUTSIDE_COLOR) {
                view[i] = 0;
            }
        }
    }

    /**
     * Shows what lies beyond the edge of the world as plain dark. The top byte of each pixel tells what's there: 1 = the
     * filler around the world, 2 = a spot without a climate, which is mostly left-over space.
     */
    private static void leaveOutFiller(int[] world) {
        int n = SIZE / 2; // one square for each cell of the map
        boolean[] out = new boolean[n * n];
        int[] todo = new int[n * n];
        int count = 0;
        for (int i = 0; i < n; i++) {
            for (int at : new int[] {i, (n - 1) * n + i, i * n, i * n + n - 1}) {
                if (!out[at] && beyond(world, at)) {
                    out[at] = true;
                    todo[count++] = at;
                }
            }
        }
        while (count > 0) {
            int at = todo[--count];
            for (int k = 0; k < 4; k++) {
                int x = at % n + (k == 0 ? 1 : k == 1 ? -1 : 0);
                int y = at / n + (k == 2 ? 1 : k == 3 ? -1 : 0);
                if (x >= 0 && y >= 0 && x < n && y < n && !out[y * n + x] && beyond(world, y * n + x)) {
                    out[y * n + x] = true;
                    todo[count++] = y * n + x;
                }
            }
        }
        // Loose threads along the seams of the filler
        for (int pass = 0; pass < 2; pass++) {
            boolean[] before = out.clone();
            for (int y = 1; y < n - 1; y++) {
                for (int x = 1; x < n - 1; x++) {
                    int around = 0;
                    for (int k = 0; k < 9; k++) {
                        around += before[(y + k / 3 - 1) * n + x + k % 3 - 1] ? 1 : 0;
                    }
                    out[y * n + x] |= around >= 6;
                }
            }
        }
        for (int i = 0; i < world.length; i++) {
            world[i] = out[(i / SIZE / 2) * n + i % SIZE / 2] ? OUTSIDE_COLOR : world[i] | 0xFF000000;
        }
    }

    private static boolean beyond(int[] world, int square) {
        int n = SIZE / 2;
        int x = square % n;
        int y = square / n;
        int kind = world[(y * SIZE + x) * 2] >>> 24;
        // The game's data also holds a piece of an unfinished map, up in the corner.
        return kind == 1 || kind == 2 && !(x > SEA_LEFT && x < SEA_RIGHT && y > SEA_TOP && y < SEA_BOTTOM)
                || x < n / 2 && y < SEA_TOP;
    }

    /** The same for games that don't tell: there it's empty space and speckled near-white filler. */
    private static void tidyEdges(int[] world) {
        int n = SIZE / 2; // works on 2x2 squares
        int[] sums = new int[(n + 1) * (n + 1)]; // how many squares above and to the left are empty or filler
        boolean[] sea = new boolean[n * n];
        for (int by = 0; by < n; by++) {
            for (int bx = 0; bx < n; bx++) {
                int at = (by * SIZE + bx) * 2;
                int r = 0;
                int g = 0;
                int b = 0;
                for (int i = 0; i < 4; i++) {
                    int c = world[at + (i >> 1) * SIZE + (i & 1)];
                    r += (c >> 16) & 0xFF;
                    g += (c >> 8) & 0xFF;
                    b += c & 0xFF;
                }
                sea[by * n + bx] = b > r + 4 * 60;
                boolean blank = r + g + b == 0 || Math.min(r, Math.min(g, b)) > 4 * 200;
                sums[(by + 1) * (n + 1) + bx + 1] = (blank ? 1 : 0) + sums[by * (n + 1) + bx + 1]
                        + sums[(by + 1) * (n + 1) + bx] - sums[by * (n + 1) + bx];
            }
        }
        for (int by = 0; by < n; by++) {
            int y0 = Math.max(by - 4, 0);
            int y1 = Math.min(by + 5, n);
            for (int bx = 0; bx < n; bx++) {
                int x0 = Math.max(bx - 4, 0);
                int x1 = Math.min(bx + 5, n);
                int blank = sums[y1 * (n + 1) + x1] - sums[y0 * (n + 1) + x1] - sums[y1 * (n + 1) + x0]
                        + sums[y0 * (n + 1) + x0];
                if (!sea[by * n + bx] && blank * 100 > (y1 - y0) * (x1 - x0) * 40) {
                    int at = (by * SIZE + bx) * 2;
                    world[at] = world[at + 1] = world[at + SIZE] = world[at + SIZE + 1] = OUTSIDE_COLOR;
                }
            }
        }
    }

    /** Draw the close-up again next time, for a panel that has just appeared or switched to it. */
    void refresh() {
        viewStep = 0;
    }
}

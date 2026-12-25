package com.fmelki.duoscreen;

/**
 * Follows the party on the world map and draws it for the second screen. Runs on the emulation thread; the
 * pictures come from the player's own ROM.
 */
final class WorldMap {
    static final int SIZE = 1024;           // the whole-world picture; one pixel covers 8x8 map pixels
    static final int VIEW_W = 360;          // the close-up picture
    static final int VIEW_H = 270;
    static final int VIEW_STEP = 2;
    /** The part of the world picture the seas and continents fill. Side areas are stored outside it. */
    static final int LEFT = 280;
    static final int TOP = 112;
    static final int RIGHT = 974;
    static final int BOTTOM = 860;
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

        /** A close-up with its top left corner at (x, y) in map pixels. The array is not touched again. */
        void closeUp(int x, int y, int[] view);

        boolean wantsCloseUp();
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
    private int viewX = -1;
    private int viewY = -1;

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
            viewX = -1;
            host.moved(false, x, y);
        }
    }

    private void drawSome() {
        if (world == null || state[2] != hash) {
            hash = state[2];
            world = new int[SIZE * SIZE];
            row = 0;
        }
        for (int i = 0; i < 4 && row >= 0; i++) {
            if (!Emulator.nativeWorldRow(row, world)) {
                return; // try this row again next time
            }
            if (++row == 32) {
                row = -1;
                tidyEdges();
                host.drawn(world);
            }
        }
        if (host.wantsCloseUp() && (viewX < 0 || Math.abs(x - viewX) + Math.abs(y - viewY) >= VIEW_STEP)) {
            int[] view = new int[VIEW_W * VIEW_H];
            int left = x - VIEW_W * VIEW_STEP / 2;
            int top = y - VIEW_H * VIEW_STEP / 2;
            if (Emulator.nativeWorldView(left, top, VIEW_STEP, VIEW_W, VIEW_H, view)) {
                viewX = x;
                viewY = y;
                host.closeUp(left, top, view);
            }
        }
    }

    /** Beyond the edge of the world is empty space and near-white filler. Shows both as plain dark. */
    private void tidyEdges() {
        for (int by = 0; by < SIZE; by += 2) {
            for (int bx = 0; bx < SIZE; bx += 2) {
                int at = by * SIZE + bx;
                int[] cell = {at, at + 1, at + SIZE, at + SIZE + 1};
                int r = 0;
                int g = 0;
                int b = 0;
                for (int i : cell) {
                    r += (world[i] >> 16) & 0xFF;
                    g += (world[i] >> 8) & 0xFF;
                    b += world[i] & 0xFF;
                }
                boolean empty = r + g + b == 0;
                if (empty || Math.min(r, Math.min(g, b)) > 4 * 200) {
                    for (int i : cell) {
                        world[i] = OUTSIDE_COLOR;
                    }
                }
            }
        }
    }

    /** Draw the close-up again next time, for a panel that has just appeared or switched to it. */
    void refresh() {
        viewX = -1;
    }
}

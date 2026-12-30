package com.fmelki.duoscreen;

/**
 * Casts one field Psynergy through the game's own menu: open it, pick a character, switch with R
 * until the right character's list is showing, turn to the page the ability is on, move down to it, and press A.
 * It reads the menu's list from memory between steps, so it adapts to the party.
 * For games whose menu addresses aren't known, it finds them the first time by watching memory change.
 */
final class CastTask {
    /** The game lists this many at a time. Down and Up go round within the page; Right and Left turn it. */
    private static final int PAGE = 5;

    interface Host {
        GameState latest();

        void toast(String msg);
    }

    private final GameProfile game;
    private final Host host;
    final int member;
    final int ability;
    int phase;
    int wait;
    int hold;
    int holdKeys;
    int tries;
    int pages;
    int downs;
    int polls;
    int[] previous = new int[0];
    int target;
    int listLength;
    int lastCursor;
    int presses;
    int aPresses;
    int[] castList = new int[0];
    boolean done;
    private final byte[] list = new byte[64];
    private final byte[] cursorBytes = new byte[0x34];

    CastTask(GameProfile game, Host host, int member, int ability) {
        this.game = game;
        this.host = host;
        this.member = member;
        this.ability = ability;
    }

    private void press(int keys, int gap) {
        holdKeys = keys;
        hold = 3;
        wait = gap;
    }

    int next() {
        if (hold > 0) {
            hold--;
            return holdKeys;
        }
        if (wait > 0) {
            wait--;
            return 0;
        }
        switch (phase) {
            case 0:
                if (game.menuPointer == 0) {
                    noteLookalikes();
                }
                previous = readMenuList();
                press(Emulator.KEY_SELECT, 16);
                phase = 1;
                break;
            case 1:
                press(Emulator.KEY_A, 20);
                phase = 2;
                break;
            case 2:
                press(Emulator.KEY_A, 0);
                polls = 0;
                phase = 3;
                break;
            case 3: {
                // Wait until the game shows a character's list (or a new one after pressing R).
                int[] shown = readMenuList();
                if (game.menuPointer == 0 && tries == 0
                        && (shown.length == 0 || java.util.Arrays.equals(shown, previous))) {
                    int elsewhere = scanForList(null); // it moves, e.g. between towns and the world map
                    if (elsewhere != 0) {
                        game.menuList = elsewhere;
                        shown = readMenuList();
                    }
                }
                boolean fresh = shown.length > 0 && (tries == 0 ? polls >= 10 || !java.util.Arrays.equals(shown, previous)
                        : !java.util.Arrays.equals(shown, previous));
                if (!fresh && polls++ < 120) {
                    return 0;
                }
                int index = indexOf(shown, ability);
                int partySize = Math.max(1, host.latest() != null ? host.latest().party.size() : 1);
                if (index >= 0 && (matchesMember(shown) || tries >= partySize)) {
                    target = index;
                    listLength = shown.length;
                    castList = shown;
                    presses = 0;
                    polls = 0;
                    phase = 4;
                    // The list shows up a few frames before the menu takes input: let it settle.
                    wait = 8;
                    return 0;
                }
                if (shown.length > 0 && tries < partySize * 2) {
                    tries++;
                    previous = shown;
                    polls = 0;
                    press(Emulator.KEY_R, 8);
                } else if (game.menuPointer == 0 && game.menuList == 0) {
                    leaveMenuOpen();
                    return 0;
                } else {
                    phase = 9; // couldn't find it: back out
                    downs = 4;
                    host.toast("Couldn't find that Psynergy in the menu");
                    return next();
                }
                break;
            }
            case 4: {
                if (game.menuCursor == 0) {
                    if (listLength == 1) {
                        wait = 24;
                        phase = 8; // only one choice, so the cursor is on it
                    } else {
                        wait = 24;
                        phase = 11;
                    }
                    return 0;
                }
                // Move the menu cursor onto the ability, watching where it really is.
                int cursor = readCursor(listLength);
                if (cursor < 0) {
                    // The cursor isn't readable while the menu is still opening: wait for it.
                    if (polls++ < 60) {
                        return 0;
                    }
                    // Still can't see it: give the menu time to settle, then count presses.
                    pages = target / PAGE;
                    downs = target % PAGE;
                    wait = 24;
                    phase = 7;
                    return 0;
                }
                polls = 0;
                if (cursor == target) {
                    wait = 2;
                    phase = 8;
                    return 0;
                }
                if (++presses > 60) {
                    phase = 9;
                    downs = 4;
                    host.toast("Couldn't reach that Psynergy in the menu");
                    return next();
                }
                lastCursor = cursor;
                polls = 0;
                press(toward(cursor), 0);
                phase = 6;
                break;
            }
            case 6: {
                // Wait for the cursor to move; if the menu ignored the press, press again.
                int cursor = readCursor(listLength);
                if (cursor != lastCursor || polls++ >= 30) {
                    phase = 4;
                    return next();
                }
                return 0;
            }
            case 7:
                if (pages > 0) {
                    pages--;
                    press(Emulator.KEY_RIGHT, 16);
                } else if (downs > 0) {
                    downs--;
                    press(Emulator.KEY_DOWN, 8);
                } else {
                    phase = 8;
                    return next();
                }
                break;
            case 8:
                press(Emulator.KEY_A, 0);
                aPresses++;
                polls = 0;
                phase = 10;
                break;
            case 10: {
                // Confirm the menu took the A: the game clears its list when the Psynergy starts
                // (or when it asks who to heal). If the list is still up, press A again.
                int[] shown = readMenuList();
                if (!java.util.Arrays.equals(shown, castList)) {
                    done = true;
                    return 0;
                }
                if (polls++ < 12) {
                    return 0;
                }
                if (aPresses < 4) {
                    phase = 8;
                    return next();
                }
                done = true;
                return 0;
            }
            case 11: // find the cursor: watch which value goes up by one with Down...
                snap0 = readStack();
                press(Emulator.KEY_DOWN, 10);
                phase = 12;
                break;
            case 12:
                snap1 = readStack();
                press(Emulator.KEY_UP, 10);
                phase = 13;
                break;
            case 13: // ...and back again with Up
                if (findCursor(readStack())) {
                    polls = 0;
                    phase = 4;
                    return next();
                }
                if (++presses < 3) {
                    phase = 11;
                    return next();
                }
                leaveMenuOpen();
                return 0;
            case 9:
                if (downs > 0) {
                    downs--;
                    press(Emulator.KEY_B, 15);
                } else {
                    done = true;
                }
                break;
            default:
                done = true;
                break;
        }
        if (hold > 0) {
            hold--;
            return holdKeys;
        }
        return 0;
    }

    /** The key that brings the cursor closer to the ability, the shorter way round. */
    private int toward(int cursor) {
        int count = (listLength + PAGE - 1) / PAGE;
        int turn = Math.floorMod(target / PAGE - cursor / PAGE, count);
        if (turn != 0) {
            return turn * 2 <= count ? Emulator.KEY_RIGHT : Emulator.KEY_LEFT;
        }
        return cursor < target ? Emulator.KEY_DOWN : Emulator.KEY_UP;
    }

    /** The game's menu is up but can't be steered reliably: hand it over rather than cast the wrong thing. */
    private void leaveMenuOpen() {
        done = true;
        host.toast("Pick it on the game screen this time");
    }

    private static final int IWRAM = 0x03000000;
    private static final int STACK = 0x03007000;
    private byte[] snap0;
    private byte[] snap1;
    private final java.util.Set<Integer> lookalikes = new java.util.HashSet<>();

    private static byte[] readStack() {
        byte[] b = new byte[0x1000];
        Emulator.nativeReadMem(STACK, b, b.length);
        return b;
    }

    private boolean findCursor(byte[] snap2) {
        int plain = -1;
        int plainCount = 0;
        for (int c = 0; c + 4 <= snap0.length; c += 4) {
            if (!movedLikeCursor(c, snap2)) {
                continue;
            }
            if (c + 0x34 <= snap0.length && movedLikeCursor(c + 0x28, snap2) && movedLikeCursor(c + 0x30, snap2)) {
                game.menuCursor = STACK + c;
                game.cursorTriple = true;
                return true;
            }
            plain = c;
            plainCount++;
        }
        if (plainCount == 1) {
            game.menuCursor = STACK + plain;
            game.cursorTriple = false;
            return true;
        }
        return false;
    }

    private boolean movedLikeCursor(int c, byte[] snap2) {
        int before = GameState.u32(snap0, c);
        int after = GameState.u32(snap1, c);
        if (before < 0 || before >= listLength) {
            return false;
        }
        int first = before - before % PAGE;
        int rows = Math.min(PAGE, listLength - first);
        return after == first + (before - first + 1) % rows
                && GameState.u32(snap2, c) == before;
    }

    /** Places that already hold a character's list before the menu opens, so aren't the menu's own list. */
    private void noteLookalikes() {
        lookalikes.clear();
        scanForList(lookalikes);
    }

    /** Looks through fast memory for any party member's list of field Psynergy. Returns the first new place. */
    private int scanForList(java.util.Set<Integer> all) {
        GameState s = host.latest();
        if (s == null) {
            return 0;
        }
        byte[] mem = new byte[0x7000];
        Emulator.nativeReadMem(IWRAM, mem, mem.length);
        for (GameState.Fighter f : s.party) {
            int[] want = f.fieldPsynergy;
            if (want.length == 0) {
                continue;
            }
            for (int at = 0; at + 2 * want.length + 2 <= mem.length; at += 2) {
                int k = 0;
                while (k < want.length && (GameState.u16(mem, at + 2 * k) & 0x3FF) == want[k]) {
                    k++;
                }
                if (k == want.length && GameState.u16(mem, at + 2 * k) == 0) {
                    if (all != null) {
                        all.add(IWRAM + at);
                    } else if (!lookalikes.contains(IWRAM + at)) {
                        return IWRAM + at;
                    }
                }
            }
        }
        return 0;
    }

    /**
     * The menu cursor's position in the list, or -1 if it can't be read. The game keeps it in three
     * places while the list is open (the second counts from the top of the page); trust it only when
     * the first and last agree, or all are changing over on the first page.
     */
    private int readCursor(int length) {
        Emulator.nativeReadMem(game.menuCursor, cursorBytes, cursorBytes.length);
        int a = cursorBytes[0] & 0xFF;
        if (!game.cursorTriple) {
            return a < Math.max(1, length) ? a : -1;
        }
        int b = cursorBytes[0x28] & 0xFF;
        int c = cursorBytes[0x30] & 0xFF;
        int value = a == b || a == c ? a : (b == c ? b : -1);
        return value >= 0 && value < Math.max(1, length) ? value : -1;
    }

    /** The game's on-screen Psynergy list, as ability IDs (flag bits removed). Empty if not showing. */
    private int[] readMenuList() {
        int at = game.menuList;
        if (game.menuPointer != 0) {
            Emulator.nativeReadMem(game.menuPointer, list, 4);
            at = GameState.u32(list, 0) + GameProfile.MENU_LIST;
        }
        if (at < IWRAM || at > IWRAM + 0x8000 - list.length) {
            return new int[0]; // no menu
        }
        Emulator.nativeReadMem(at, list, list.length);
        int[] out = new int[32];
        int n = 0;
        for (int k = 0; k < 32; k++) {
            int v = GameState.u16(list, 2 * k) & 0x3FF;
            if (v == 0) {
                break;
            }
            if (!game.field.get(v)) {
                return new int[0]; // not a field Psynergy list (stale or unrelated data)
            }
            out[n++] = v;
        }
        return java.util.Arrays.copyOf(out, n);
    }

    private boolean matchesMember(int[] shown) {
        GameState s = host.latest();
        if (s == null) {
            return true;
        }
        for (GameState.Fighter f : s.party) {
            if (f.id == member) {
                return java.util.Arrays.equals(f.fieldPsynergy, shown);
            }
        }
        return true;
    }

    private static int indexOf(int[] a, int v) {
        for (int i = 0; i < a.length; i++) {
            if (a[i] == v) {
                return i;
            }
        }
        return -1;
    }
}

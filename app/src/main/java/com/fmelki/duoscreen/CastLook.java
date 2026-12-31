package com.fmelki.duoscreen;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** How the player arranged the touch Psynergy page. Only used on the UI thread. */
final class CastLook {
    static final int ART_OFF = 0;
    static final int ART_GAME = 1;
    static final int ART_OWN = 2;
    static final String[] ART_LABELS = {"off", "portraits", "my pictures"};

    boolean icons;          // square buttons with just the picture
    boolean sprites = true;
    int art = ART_OFF;
    private final List<Integer> heroes = new ArrayList<>();
    private final Map<Integer, List<Integer>> order = new HashMap<>();
    private final Set<Integer> hidden = new HashSet<>(); // hero << 16 | ability

    /** The items in the chosen order; ones that were never placed stay behind them as the game has them. */
    private static List<Integer> arrange(List<Integer> items, List<Integer> wanted) {
        List<Integer> out = new ArrayList<>();
        if (wanted != null) {
            for (int i : wanted) {
                if (items.contains(i) && !out.contains(i)) {
                    out.add(i);
                }
            }
        }
        for (int i : items) {
            if (!out.contains(i)) {
                out.add(i);
            }
        }
        return out;
    }

    List<Integer> heroes(List<Integer> party) {
        return arrange(party, heroes);
    }

    List<Integer> abilities(int hero, int[] all) {
        List<Integer> items = new ArrayList<>();
        for (int i : all) {
            items.add(i);
        }
        return arrange(items, order.get(hero));
    }

    boolean isHidden(int hero, int ability) {
        return hidden.contains(hero << 16 | ability);
    }

    void toggleHidden(int hero, int ability) {
        int key = hero << 16 | ability;
        if (!hidden.remove(key)) {
            hidden.add(key);
        }
    }

    /** Puts one of the hero's abilities at another place among the ones shown. */
    void move(int hero, int[] all, int ability, int to) {
        order.put(hero, moved(order.get(hero), abilities(hero, all), ability, to));
    }

    void moveHero(List<Integer> party, int hero, int by) {
        List<Integer> now = heroes(party);
        List<Integer> next = moved(heroes, now, hero, now.indexOf(hero) + by);
        heroes.clear();
        heroes.addAll(next);
    }

    /** Things that aren't there at the moment, like someone who left the party, keep their place at the end. */
    private static List<Integer> moved(List<Integer> saved, List<Integer> shown, int item, int to) {
        List<Integer> out = new ArrayList<>(shown);
        if (out.remove((Integer) item)) {
            out.add(Math.max(0, Math.min(out.size(), to)), item);
        }
        if (saved != null) {
            for (int i : saved) {
                if (!out.contains(i)) {
                    out.add(i);
                }
            }
        }
        return out;
    }

    void resetOrder() {
        heroes.clear();
        order.clear();
        hidden.clear();
    }

    // ---------------------------------------------------------------- saving

    /** One line: switches, heroes, hidden ones, then each hero's order. */
    String save() {
        StringBuilder sb = new StringBuilder();
        sb.append(icons ? 1 : 0).append(',').append(sprites ? 1 : 0).append(',').append(art);
        sb.append(';').append(join(heroes)).append(';').append(join(hidden));
        for (Map.Entry<Integer, List<Integer>> e : order.entrySet()) {
            sb.append(';').append(e.getKey()).append(':').append(join(e.getValue()));
        }
        return sb.toString();
    }

    static CastLook load(String saved) {
        CastLook look = new CastLook();
        if (saved == null) {
            return look;
        }
        try {
            String[] parts = saved.split(";", -1);
            List<Integer> switches = split(parts[0]);
            look.icons = switches.get(0) != 0;
            look.sprites = switches.get(1) != 0;
            look.art = Math.max(0, Math.min(ART_LABELS.length - 1, switches.get(2)));
            look.heroes.addAll(split(parts[1]));
            look.hidden.addAll(split(parts[2]));
            for (int i = 3; i < parts.length; i++) {
                int at = parts[i].indexOf(':');
                look.order.put(Integer.parseInt(parts[i].substring(0, at)), split(parts[i].substring(at + 1)));
            }
        } catch (RuntimeException e) {
            return new CastLook(); // damaged
        }
        return look;
    }

    private static String join(Iterable<Integer> list) {
        StringBuilder sb = new StringBuilder();
        for (int i : list) {
            sb.append(sb.length() > 0 ? "," : "").append(i);
        }
        return sb.toString();
    }

    private static List<Integer> split(String s) {
        List<Integer> out = new ArrayList<>();
        for (String x : s.split(",")) {
            if (!x.isEmpty()) {
                out.add(Integer.parseInt(x));
            }
        }
        return out;
    }
}

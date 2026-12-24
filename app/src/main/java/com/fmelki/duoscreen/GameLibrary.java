package com.fmelki.duoscreen;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** The games DuoScreen has a copy of. Each has its own folder, so saves and save states never mix. */
final class GameLibrary {
    static final class Game {
        final File dir;
        final String key;
        final String name;
        final File rom;
        final File save;

        Game(File dir, String name) {
            this.dir = dir;
            this.key = dir.getName();
            this.name = name;
            rom = new File(dir, "game.gba");
            save = new File(dir, "game.sav");
        }
    }

    private static final int MAX_ROM = 64 * 1024 * 1024;

    private final File root;
    private final File cache;

    GameLibrary(File filesDir, File cacheDir) {
        root = new File(filesDir, "games");
        cache = cacheDir;
        root.mkdirs();
    }

    List<Game> list() {
        List<Game> out = new ArrayList<>();
        File[] dirs = root.listFiles();
        if (dirs != null) {
            for (File d : dirs) {
                Game g = open(d.getName());
                if (g != null) {
                    out.add(g);
                }
            }
        }
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    Game open(String key) {
        if (key == null || key.isEmpty()) {
            return null;
        }
        File dir = new File(root, key);
        Game g = new Game(dir, readName(dir));
        return g.rom.exists() ? g : null;
    }

    /**
     * Copies a game in from another app (a .gba, or a .zip holding one). Opening the same file again, even a
     * newer version under the same name, keeps its saves. Returns null if it isn't a GBA game.
     */
    Game add(ContentResolver resolver, Uri uri) {
        File staged = new File(cache, "incoming.gba");
        try {
            String fileName = displayName(resolver, uri);
            String inner = copyRom(resolver, uri, staged);
            if (inner != null) {
                fileName = inner;
            }
            return install(staged, fileName);
        } catch (IOException | RuntimeException e) {
            return null;
        } finally {
            staged.delete();
        }
    }

    /** Moves in the single game that versions before the game list kept. */
    Game migrate(File filesDir, String oldName) {
        File old = new File(filesDir, "game.gba");
        if (!old.exists()) {
            return null;
        }
        Game g;
        try {
            g = install(old, oldName);
        } catch (IOException e) {
            return null;
        }
        if (g == null || g.save.exists()) {
            return g;
        }
        new File(filesDir, "game.sav").renameTo(g.save);
        String[] slots = {"quick", "slot1", "slot2", "slot3", "slot4", "slot5"};
        for (String s : slots) {
            new File(filesDir, s + ".ss").renameTo(new File(g.dir, s + ".ss"));
            new File(filesDir, s + ".png").renameTo(new File(g.dir, s + ".png"));
        }
        return g;
    }

    private Game install(File staged, String fileName) throws IOException {
        String code = GameProfile.readCode(staged);
        if (code == null) {
            return null;
        }
        String name = fileName;
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        String key = (name + "-" + code).replaceAll("[^A-Za-z0-9 ()_.-]", "_");
        if (key.length() > 100) {
            key = key.substring(0, 80) + Integer.toHexString(key.hashCode());
        }
        Game g = new Game(new File(root, key), name);
        if (!g.dir.isDirectory() && !g.dir.mkdirs()) {
            return null;
        }
        if (!g.rom.exists() || g.rom.length() != staged.length() || crc(g.rom) != crc(staged)) {
            if (g.rom.exists() && !g.rom.delete()) {
                return null;
            }
            if (!staged.renameTo(g.rom)) {
                copy(new FileInputStream(staged), g.rom);
            }
        }
        try (OutputStream out = new FileOutputStream(new File(g.dir, "name.txt"))) {
            out.write(name.getBytes(StandardCharsets.UTF_8));
        }
        return g;
    }

    private static String readName(File dir) {
        File f = new File(dir, "name.txt");
        byte[] b = new byte[(int) Math.min(1024, f.length())];
        try (InputStream in = new FileInputStream(f)) {
            int n = in.read(b);
            if (n > 0) {
                return new String(b, 0, n, StandardCharsets.UTF_8);
            }
        } catch (IOException ignored) {
            // Fall back to the folder's name.
        }
        return dir.getName();
    }

    private static String displayName(ContentResolver resolver, Uri uri) {
        if ("content".equals(uri.getScheme())) {
            try (Cursor c = resolver.query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst() && c.getString(0) != null) {
                    return c.getString(0);
                }
            } catch (RuntimeException ignored) {
                // Use the address instead.
            }
        }
        String last = uri.getLastPathSegment();
        if (last == null) {
            return "Game.gba";
        }
        return last.substring(Math.max(last.lastIndexOf('/'), last.lastIndexOf(':')) + 1);
    }

    /** Copies the game to dest. For a zip, takes the first .gba inside and returns its name. */
    private static String copyRom(ContentResolver resolver, Uri uri, File dest) throws IOException {
        InputStream raw = resolver.openInputStream(uri);
        if (raw == null) {
            throw new IOException("can't open");
        }
        try (BufferedInputStream in = new BufferedInputStream(raw, 1 << 16)) {
            in.mark(4);
            boolean zip = in.read() == 'P' && in.read() == 'K';
            in.reset();
            if (!zip) {
                copy(in, dest);
                return null;
            }
            ZipInputStream z = new ZipInputStream(in);
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                String n = e.getName();
                if (!e.isDirectory() && n.toLowerCase(Locale.ROOT).endsWith(".gba")) {
                    copy(z, dest);
                    return n.substring(n.lastIndexOf('/') + 1);
                }
            }
            throw new IOException("no .gba in the zip");
        }
    }

    private static void copy(InputStream in, File dest) throws IOException {
        try (InputStream from = in; OutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[1 << 16];
            long total = 0;
            int n;
            while ((n = from.read(buf)) > 0) {
                total += n;
                if (total > MAX_ROM) {
                    throw new IOException("too big");
                }
                out.write(buf, 0, n);
            }
        }
    }

    private static long crc(File f) throws IOException {
        CRC32 crc = new CRC32();
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                crc.update(buf, 0, n);
            }
        }
        return crc.getValue();
    }
}

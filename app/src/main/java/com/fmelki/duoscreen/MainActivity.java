package com.fmelki.duoscreen;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.hardware.display.DisplayManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Top screen: runs the game and handles controller input. */
public final class MainActivity extends Activity implements CompanionView.Listener {
    static volatile MainActivity instance;

    private static final int REQ_ROM = 41;
    private static final int CMD_SAVE = 1;
    private static final int CMD_LOAD = 2;
    private static final double GBA_FPS = 59.7275;

    private File romFile;
    private File saveFile;
    private Settings settings;

    private GameView gameView;
    private CompanionView companion;
    private CompanionPresentation presentation;
    private EmuThread emu;
    private RenderThread render;
    private final MacroPlayer macro = new MacroPlayer();
    private final ConcurrentLinkedQueue<int[]> commands = new ConcurrentLinkedQueue<>();

    // Shared frame between the emulation and drawing threads
    private final Object frameLock = new Object();
    private final int[] sharedPixels = new int[Emulator.WIDTH * Emulator.HEIGHT];
    private boolean frameReady;

    private volatile int padKeys;
    private volatile int stickKeys;
    private volatile int hatKeys;
    private volatile boolean fastToggle;
    private volatile boolean fastHeld;
    private volatile boolean speedChanged;
    private volatile GameState latest;

    // Main-thread-only state
    private int listening = -1;
    private boolean sawKeyL2;
    private boolean sawKeyR2;
    private boolean axisL2;
    private boolean axisR2;
    private long lastBack;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        instance = this;
        settings = new Settings(getSharedPreferences("duoscreen", MODE_PRIVATE));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        romFile = new File(getFilesDir(), "game.gba");
        saveFile = new File(getFilesDir(), "game.sav");

        if (romFile.exists()) {
            startGame();
        } else {
            Toast.makeText(this, "Choose your .gba file", Toast.LENGTH_LONG).show();
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            pick.setType("*/*");
            startActivityForResult(pick, REQ_ROM);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_ROM) {
            return;
        }
        if (resultCode == RESULT_OK && data != null && data.getData() != null && copyRom(data.getData())) {
            startGame();
        } else {
            Toast.makeText(this, "DuoScreen needs a .gba file to start", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private boolean copyRom(Uri uri) {
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(romFile)) {
            if (in == null) {
                return false;
            }
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return true;
        } catch (Exception e) {
            romFile.delete();
            return false;
        }
    }

    private void startGame() {
        gameView = new GameView(this);
        Display second = findSecondDisplay();
        boolean placed = false;
        if (second != null) {
            setContentView(gameView);
            placed = showOnSecondDisplay(second);
        }
        if (!placed) {
            // Single screen: game on the left, companion on the right.
            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.HORIZONTAL);
            CompanionView view = new CompanionView(this);
            root.addView(gameView, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 3f));
            root.addView(view, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 2f));
            setContentView(root);
            attachCompanion(view);
        }
        hideSystemBars();
        render = new RenderThread();
        render.start();
        emu = new EmuThread();
        emu.start();
    }

    private Display findSecondDisplay() {
        DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        for (Display d : dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY) {
                return d;
            }
        }
        for (Display d : dm.getDisplays()) {
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY) {
                return d;
            }
        }
        return null;
    }

    private boolean showOnSecondDisplay(Display display) {
        try {
            presentation = new CompanionPresentation(this, display);
            presentation.show();
            return true;
        } catch (RuntimeException e) {
            presentation = null;
        }
        try {
            Intent i = new Intent(this, CompanionActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            ActivityOptions opts = ActivityOptions.makeBasic().setLaunchDisplayId(display.getDisplayId());
            startActivity(i, opts.toBundle());
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    void attachCompanion(CompanionView view) {
        companion = view;
        view.setListener(this);
        refreshCompanion();
        refreshSlots();
        if (latest != null) {
            view.setState(latest);
        }
    }

    private void refreshCompanion() {
        CompanionView view = companion;
        if (view == null) {
            return;
        }
        view.setToggles(fastToggle, settings.enemyInfo);
        view.setSpeedIndex(settings.speedIndex);
        view.setKeyLabels(settings.keyLabels());
        view.setListening(listening);
    }

    // ---------------------------------------------------------------- save states

    private File slotFile(int slot) {
        return new File(getFilesDir(), slot == 0 ? "quick.ss" : "slot" + slot + ".ss");
    }

    private File thumbFile(int slot) {
        return new File(getFilesDir(), slot == 0 ? "quick.png" : "slot" + slot + ".png");
    }

    private static String slotName(int slot) {
        return slot == 0 ? "quick save" : "slot " + slot;
    }

    /** Reads slot files and thumbnails. UI thread. */
    void refreshSlots() {
        CompanionView view = companion;
        if (view == null) {
            return;
        }
        CompanionView.Slot[] slots = new CompanionView.Slot[CompanionView.SLOTS];
        for (int i = 0; i < slots.length; i++) {
            CompanionView.Slot s = new CompanionView.Slot();
            File f = slotFile(i);
            s.exists = f.exists();
            if (s.exists) {
                s.time = f.lastModified();
                File t = thumbFile(i);
                if (t.exists()) {
                    s.thumb = BitmapFactory.decodeFile(t.getAbsolutePath());
                }
            }
            slots[i] = s;
        }
        view.setSlots(slots);
    }

    // ---------------------------------------------------------------- lifecycle

    private void hideSystemBars() {
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            c.hide(WindowInsets.Type.systemBars());
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemBars();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (emu != null) {
            emu.paused = false;
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (emu != null) {
            emu.paused = true;
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (listening >= 0) {
            listening = -1;
            refreshCompanion();
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBack < 2000) {
            super.onBackPressed();
        } else {
            lastBack = now;
            Toast.makeText(this, "Press back again to exit", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        if (emu != null) {
            emu.shutdown();
        }
        if (render != null) {
            render.shutdown();
        }
        if (presentation != null) {
            presentation.dismiss();
        }
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        return handleKey(event) || super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return handleMotion(event) || super.dispatchGenericMotionEvent(event);
    }

    boolean handleKey(KeyEvent e) {
        int code = e.getKeyCode();
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_HOME:
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_POWER:
                return false;
            case KeyEvent.KEYCODE_BUTTON_L2:
                sawKeyL2 = true;
                break;
            case KeyEvent.KEYCODE_BUTTON_R2:
                sawKeyR2 = true;
                break;
            default:
                break;
        }
        int action = e.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) {
            return false;
        }
        return onButton(code, action == KeyEvent.ACTION_DOWN, e.getRepeatCount());
    }

    private boolean onButton(int code, boolean down, int repeat) {
        if (listening >= 0) {
            if (down && repeat == 0) {
                settings.bind(listening, code);
                listening = -1;
                padKeys = 0;
                fastHeld = false;
                refreshCompanion();
            }
            return true;
        }
        int act = settings.actionFor(code);
        if (act < 0) {
            return false;
        }
        int bit = Settings.GBA_BITS[act];
        if (bit != 0) {
            if (down) {
                padKeys |= bit;
            } else {
                padKeys &= ~bit;
            }
            return true;
        }
        if (act == Settings.ACT_FAST_HOLD) {
            fastHeld = down;
            return true;
        }
        if (!down || repeat > 0) {
            return true;
        }
        switch (act) {
            case Settings.ACT_FAST_TOGGLE:
                fastToggle = !fastToggle;
                refreshCompanion();
                break;
            case Settings.ACT_QUICK_SAVE:
                commands.add(new int[] {CMD_SAVE, 0});
                break;
            case Settings.ACT_QUICK_LOAD:
                if (slotFile(0).exists()) {
                    commands.add(new int[] {CMD_LOAD, 0});
                } else {
                    toast("No quick save yet");
                }
                break;
            default:
                break;
        }
        return true;
    }

    boolean handleMotion(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK
                || e.getAction() != MotionEvent.ACTION_MOVE) {
            return false;
        }
        stickKeys = directions(e.getAxisValue(MotionEvent.AXIS_X), e.getAxisValue(MotionEvent.AXIS_Y));
        hatKeys = directions(e.getAxisValue(MotionEvent.AXIS_HAT_X), e.getAxisValue(MotionEvent.AXIS_HAT_Y));
        // Analog triggers become L2/R2 presses, unless the device already sends them as buttons.
        if (!sawKeyL2) {
            boolean l2 = Math.max(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE)) > 0.5f;
            if (l2 != axisL2) {
                axisL2 = l2;
                onButton(KeyEvent.KEYCODE_BUTTON_L2, l2, 0);
            }
        }
        if (!sawKeyR2) {
            boolean r2 = Math.max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS)) > 0.5f;
            if (r2 != axisR2) {
                axisR2 = r2;
                onButton(KeyEvent.KEYCODE_BUTTON_R2, r2, 0);
            }
        }
        return true;
    }

    private static int directions(float x, float y) {
        int k = 0;
        if (x < -0.5f) k |= Emulator.KEY_LEFT;
        if (x > 0.5f) k |= Emulator.KEY_RIGHT;
        if (y < -0.5f) k |= Emulator.KEY_UP;
        if (y > 0.5f) k |= Emulator.KEY_DOWN;
        return k;
    }

    // ---------------------------------------------------------------- touch

    @Override
    public void onAction(int action, int arg) {
        GameState s = latest;
        boolean battle = s != null && s.inBattle;
        switch (action) {
            case CompanionView.A_PSYNERGY:
                if (fieldMacroAllowed(battle)) {
                    macro.press(Emulator.KEY_SELECT, 20).press(Emulator.KEY_A, 30);
                }
                break;
            case CompanionView.A_DJINN:
                if (s != null && !s.anyDjinn) {
                    toast("No Djinn yet");
                } else if (fieldMacroAllowed(battle)) {
                    macro.press(Emulator.KEY_SELECT, 20).press(Emulator.KEY_RIGHT, 8).press(Emulator.KEY_A, 30);
                }
                break;
            case CompanionView.A_ITEMS:
                if (fieldMacroAllowed(battle)) {
                    macro.press(Emulator.KEY_SELECT, 20).press(Emulator.KEY_LEFT, 8)
                            .press(Emulator.KEY_LEFT, 8).press(Emulator.KEY_A, 30);
                }
                break;
            case CompanionView.A_STATUS:
                if (fieldMacroAllowed(battle)) {
                    macro.press(Emulator.KEY_SELECT, 20).press(Emulator.KEY_LEFT, 8).press(Emulator.KEY_A, 30);
                }
                break;
            case CompanionView.A_L:
                macro.hold(Emulator.KEY_L, 6);
                break;
            case CompanionView.A_R:
                macro.hold(Emulator.KEY_R, 6);
                break;
            case CompanionView.A_FAST:
                fastToggle = !fastToggle;
                break;
            case CompanionView.A_QUICK_SAVE:
                commands.add(new int[] {CMD_SAVE, 0});
                break;
            case CompanionView.A_QUICK_LOAD:
                if (slotFile(0).exists()) {
                    commands.add(new int[] {CMD_LOAD, 0});
                } else {
                    toast("No quick save yet");
                }
                break;
            case CompanionView.A_SLOT_SAVE:
                commands.add(new int[] {CMD_SAVE, arg});
                break;
            case CompanionView.A_SLOT_LOAD:
                if (slotFile(arg).exists()) {
                    commands.add(new int[] {CMD_LOAD, arg});
                }
                break;
            case CompanionView.A_ENEMY_INFO:
                settings.setEnemyInfo(!settings.enemyInfo);
                break;
            case CompanionView.A_BIND:
                listening = listening == arg ? -1 : arg;
                padKeys = 0;
                break;
            case CompanionView.A_RESET_CONTROLS:
                listening = -1;
                settings.resetControls();
                toast("Controls reset");
                break;
            case CompanionView.A_SPEED:
                settings.setSpeed(arg);
                speedChanged = true;
                break;
            case CompanionView.A_PAGE:
                if (arg != CompanionView.PAGE_CONTROLS) {
                    listening = -1;
                }
                if (arg == CompanionView.PAGE_STATES) {
                    refreshSlots();
                }
                break;
            default:
                break;
        }
        refreshCompanion();
    }

    private boolean fieldMacroAllowed(boolean battle) {
        if (battle) {
            toast("Menus open from the field, not in battle");
            return false;
        }
        return !macro.busy();
    }

    private void toast(String msg) {
        runOnUiThread(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
    }

    // ---------------------------------------------------------------- drawing thread

    /** Draws the newest frame on the top screen, so waiting for the display never slows the game. */
    private final class RenderThread extends Thread {
        private volatile boolean running = true;

        RenderThread() {
            super("duoscreen-render");
        }

        void shutdown() {
            running = false;
            synchronized (frameLock) {
                frameLock.notifyAll();
            }
            try {
                join(1000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public void run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
            int[] pixels = new int[Emulator.WIDTH * Emulator.HEIGHT];
            Bitmap frame = Bitmap.createBitmap(Emulator.WIDTH, Emulator.HEIGHT, Bitmap.Config.ARGB_8888);
            while (running) {
                synchronized (frameLock) {
                    while (!frameReady && running) {
                        try {
                            frameLock.wait(100);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                    if (!running) {
                        return;
                    }
                    System.arraycopy(sharedPixels, 0, pixels, 0, pixels.length);
                    frameReady = false;
                }
                frame.setPixels(pixels, 0, Emulator.WIDTH, 0, 0, Emulator.WIDTH, Emulator.HEIGHT);
                gameView.drawFrame(frame);
            }
        }
    }

    // ---------------------------------------------------------------- emulation thread

    private final class EmuThread extends Thread {
        volatile boolean running = true;
        volatile boolean paused;

        private final int[] pixels = new int[Emulator.WIDTH * Emulator.HEIGHT];
        private final short[] audio = new short[8192];
        private final GameState.Raw raw = new GameState.Raw();
        private final GameState.Tracker tracker = new GameState.Tracker();
        private AudioTrack track;
        private long frames;
        private long lastRead;

        EmuThread() {
            super("duoscreen-emu");
        }

        void shutdown() {
            running = false;
            try {
                join(2000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public void run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
            if (!Emulator.nativeOpen(romFile.getAbsolutePath(), saveFile.getAbsolutePath())) {
                romFile.delete();
                toast("Couldn't open that file. Restart DuoScreen and pick your .gba again.");
                return;
            }
            int rate = deviceSampleRate();
            Emulator.nativeSetOutputRate(rate);
            track = createTrack(rate);

            final double frameNs = 1e9 / GBA_FPS;
            long timerNext = System.nanoTime();
            boolean wasFast = false;
            long ffStart = 0;
            long ffFrames = 0;
            long meterStart = System.nanoTime();
            long meterFrames = 0;

            while (running) {
                if (paused) {
                    if (track != null && track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause();
                    }
                    wasFast = false;
                    sleepQuietly(30);
                    timerNext = System.nanoTime();
                    meterStart = timerNext;
                    meterFrames = 0;
                    continue;
                }
                int[] cmd;
                while ((cmd = commands.poll()) != null) {
                    runCommand(cmd[0], cmd[1]);
                }

                boolean fast = fastToggle || fastHeld;
                if (fast) {
                    if (track != null && track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause();
                        track.flush();
                    }
                    long now = System.nanoTime();
                    if (!wasFast || speedChanged) {
                        speedChanged = false;
                        ffStart = now;
                        ffFrames = 0;
                    }
                    float speed = Settings.SPEEDS[settings.speedIndex];
                    if (speed > 0) {
                        double perNs = GBA_FPS * speed / 1e9;
                        long target = (long) ((now - ffStart) * perNs) + 1;
                        if (target - ffFrames > 30) {
                            ffFrames = target - 30; // the device can't keep up: don't try to catch up
                        }
                        int ran = 0;
                        while (ffFrames < target && ran < 30) {
                            stepFrame(false);
                            ffFrames++;
                            ran++;
                        }
                        meterFrames += ran;
                        publishFrame();
                        long nextDue = ffStart + (long) (ffFrames / perNs);
                        sleepUntil(nextDue);
                    } else {
                        long end = now + 12_000_000L;
                        do {
                            stepFrame(false);
                            meterFrames++;
                        } while (System.nanoTime() < end);
                        publishFrame();
                    }
                    wasFast = true;
                    timerNext = System.nanoTime();
                } else {
                    if (wasFast) {
                        wasFast = false;
                        timerNext = System.nanoTime();
                    }
                    if (track != null && track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                        track.play();
                    }
                    stepFrame(true);
                    meterFrames++;
                    publishFrame();
                    if (track == null) {
                        // No sound output: keep time with the clock instead.
                        timerNext += (long) frameNs;
                        long now = System.nanoTime();
                        if (now - timerNext > 100_000_000L) {
                            timerNext = now;
                        }
                        sleepUntil(timerNext);
                    }
                }

                maybeReadState();

                long now = System.nanoTime();
                if (now - meterStart >= 1_000_000_000L) {
                    int percent = (int) Math.round(meterFrames / ((now - meterStart) / 1e9) / GBA_FPS * 100);
                    meterStart = now;
                    meterFrames = 0;
                    CompanionView view = companion;
                    if (view != null) {
                        view.post(() -> view.setSpeedPercent(percent));
                    }
                }
            }
            if (track != null) {
                track.release();
            }
            Emulator.nativeClose();
        }

        /** Runs one game frame. With sound on, the blocking write keeps the game at real speed. */
        private void stepFrame(boolean withSound) {
            int keys = padKeys | stickKeys | hatKeys | macro.next();
            Emulator.nativeRunFrame(keys);
            frames++;
            int n = Emulator.nativeReadAudio(audio);
            if (withSound && track != null && n > 0) {
                track.write(audio, 0, n * 2, AudioTrack.WRITE_BLOCKING);
            }
        }

        private void publishFrame() {
            Emulator.nativeGetFrame(pixels);
            synchronized (frameLock) {
                System.arraycopy(pixels, 0, sharedPixels, 0, pixels.length);
                frameReady = true;
                frameLock.notifyAll();
            }
        }

        private void maybeReadState() {
            if (frames - lastRead < 6) {
                return;
            }
            lastRead = frames;
            raw.read();
            GameState s = GameState.parse(raw, tracker);
            latest = s;
            CompanionView view = companion;
            if (view != null) {
                view.post(() -> view.setState(s));
            }
        }

        private void runCommand(int cmd, int slot) {
            File state = slotFile(slot);
            if (cmd == CMD_SAVE) {
                boolean ok = Emulator.nativeSaveState(state.getAbsolutePath());
                if (ok) {
                    Emulator.nativeGetFrame(pixels);
                    Bitmap thumb = Bitmap.createBitmap(pixels, Emulator.WIDTH, Emulator.HEIGHT, Bitmap.Config.ARGB_8888);
                    try (FileOutputStream out = new FileOutputStream(thumbFile(slot))) {
                        thumb.compress(Bitmap.CompressFormat.PNG, 100, out);
                    } catch (Exception ignored) {
                        // The thumbnail is optional.
                    }
                    runOnUiThread(MainActivity.this::refreshSlots);
                }
                toast(ok ? "Saved to " + slotName(slot) : "Couldn't save");
            } else if (cmd == CMD_LOAD) {
                boolean ok = state.exists() && Emulator.nativeLoadState(state.getAbsolutePath());
                tracker.reset();
                lastRead = 0;
                toast(ok ? "Loaded " + slotName(slot) : "Couldn't load " + slotName(slot));
            }
        }

        private int deviceSampleRate() {
            try {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                String r = am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE);
                if (r != null) {
                    int v = Integer.parseInt(r);
                    if (v >= 8000 && v <= 192000) {
                        return v;
                    }
                }
            } catch (RuntimeException ignored) {
                // Fall through to the common default.
            }
            return 48000;
        }

        private AudioTrack createTrack(int rate) {
            try {
                int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
                return new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_GAME)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(rate)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                                .build())
                        .setBufferSizeInBytes(Math.max(min * 2, rate / 12 * 4))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();
            } catch (RuntimeException e) {
                return null;
            }
        }
    }

    private static void sleepUntil(long deadlineNs) {
        long wait = deadlineNs - System.nanoTime();
        if (wait <= 0) {
            return;
        }
        try {
            Thread.sleep(wait / 1_000_000L, (int) (wait % 1_000_000L));
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}

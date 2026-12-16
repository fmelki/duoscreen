package com.fmelki.duoscreen;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.hardware.display.DisplayManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.net.Uri;
import android.os.Bundle;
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

/** Top screen: runs the game and handles controller input. */
public final class MainActivity extends Activity implements CompanionView.Listener {
    static volatile MainActivity instance;

    private static final int REQ_ROM = 41;
    private static final int CMD_SAVE = 1;
    private static final int CMD_LOAD = 2;

    private File romFile;
    private File saveFile;
    private File quickState;
    private SharedPreferences prefs;

    private GameView gameView;
    private CompanionView companion;
    private CompanionPresentation presentation;
    private EmuThread emu;
    private final MacroPlayer macro = new MacroPlayer();

    private volatile int padKeys;
    private volatile int stickKeys;
    private volatile int hatKeys;
    private volatile boolean fastToggle;
    private volatile boolean fastHeld;
    private volatile boolean fastAxis;
    private volatile boolean swapAB;
    private volatile boolean enemyInfo = true;
    private volatile int pendingCommand;
    private volatile GameState latest;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        instance = this;
        prefs = getSharedPreferences("duoscreen", MODE_PRIVATE);
        swapAB = prefs.getBoolean("swapAB", false);
        enemyInfo = prefs.getBoolean("enemyInfo", true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        romFile = new File(getFilesDir(), "game.gba");
        saveFile = new File(getFilesDir(), "game.sav");
        quickState = new File(getFilesDir(), "quick.ss");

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
        view.setToggles(fastToggle, enemyInfo, swapAB);
        if (latest != null) {
            view.setState(latest);
        }
    }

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
    protected void onDestroy() {
        if (emu != null) {
            emu.shutdown();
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
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        boolean up = e.getAction() == KeyEvent.ACTION_UP;
        if (code == KeyEvent.KEYCODE_BUTTON_R2) {
            if (down) {
                fastHeld = true;
            } else if (up) {
                fastHeld = false;
            }
            return true;
        }
        int bit = mapKey(code);
        if (bit == 0) {
            return false;
        }
        if (down) {
            padKeys |= bit;
        } else if (up) {
            padKeys &= ~bit;
        }
        return true;
    }

    private int mapKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_B: // right face button
                return swapAB ? Emulator.KEY_B : Emulator.KEY_A;
            case KeyEvent.KEYCODE_BUTTON_A: // bottom face button
                return swapAB ? Emulator.KEY_A : Emulator.KEY_B;
            case KeyEvent.KEYCODE_BUTTON_L1:
                return Emulator.KEY_L;
            case KeyEvent.KEYCODE_BUTTON_R1:
                return Emulator.KEY_R;
            case KeyEvent.KEYCODE_BUTTON_START:
                return Emulator.KEY_START;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                return Emulator.KEY_SELECT;
            case KeyEvent.KEYCODE_DPAD_UP:
                return Emulator.KEY_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return Emulator.KEY_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return Emulator.KEY_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return Emulator.KEY_RIGHT;
            default:
                return 0;
        }
    }

    boolean handleMotion(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK
                || e.getAction() != MotionEvent.ACTION_MOVE) {
            return false;
        }
        stickKeys = directions(e.getAxisValue(MotionEvent.AXIS_X), e.getAxisValue(MotionEvent.AXIS_Y));
        hatKeys = directions(e.getAxisValue(MotionEvent.AXIS_HAT_X), e.getAxisValue(MotionEvent.AXIS_HAT_Y));
        float trigger = Math.max(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS));
        fastAxis = trigger > 0.5f;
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

    // ---------------------------------------------------------------- touch menu

    @Override
    public void onAction(int action) {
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
            case CompanionView.A_SAVE:
                pendingCommand = CMD_SAVE;
                break;
            case CompanionView.A_LOAD:
                if (quickState.exists()) {
                    pendingCommand = CMD_LOAD;
                } else {
                    toast("No quick save yet");
                }
                break;
            case CompanionView.A_ENEMY_INFO:
                enemyInfo = !enemyInfo;
                prefs.edit().putBoolean("enemyInfo", enemyInfo).apply();
                break;
            case CompanionView.A_SWAP_AB:
                swapAB = !swapAB;
                padKeys = 0;
                prefs.edit().putBoolean("swapAB", swapAB).apply();
                break;
            default:
                break;
        }
        if (companion != null) {
            companion.setToggles(fastToggle, enemyInfo, swapAB);
        }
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

    // ---------------------------------------------------------------- emulation

    private final class EmuThread extends Thread {
        volatile boolean running = true;
        volatile boolean paused;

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
            if (!Emulator.nativeOpen(romFile.getAbsolutePath(), saveFile.getAbsolutePath())) {
                romFile.delete();
                toast("Couldn't open that file. Restart DuoScreen and pick your .gba again.");
                return;
            }
            AudioTrack track = createTrack(Emulator.nativeAudioRate());
            int[] pixels = new int[Emulator.WIDTH * Emulator.HEIGHT];
            Bitmap frame = Bitmap.createBitmap(Emulator.WIDTH, Emulator.HEIGHT, Bitmap.Config.ARGB_8888);
            short[] audio = new short[8192];
            GameState.Raw raw = new GameState.Raw();
            GameState.Tracker tracker = new GameState.Tracker();
            long frames = 0;
            long lastRead = 0;

            while (running) {
                if (paused) {
                    if (track != null && track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause();
                    }
                    sleepQuietly(30);
                    continue;
                }
                if (track != null && track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                    track.play();
                }
                int cmd = pendingCommand;
                if (cmd != 0) {
                    pendingCommand = 0;
                    runCommand(cmd);
                }

                boolean fast = fastToggle || fastHeld || fastAxis;
                int steps = fast ? 4 : 1;
                long start = System.nanoTime();
                for (int i = 0; i < steps; i++) {
                    int keys = padKeys | stickKeys | hatKeys | macro.next();
                    Emulator.nativeRunFrame(keys);
                    int n = Emulator.nativeReadAudio(audio);
                    if (!fast && track != null && n > 0) {
                        track.write(audio, 0, n * 2, AudioTrack.WRITE_BLOCKING);
                    }
                    frames++;
                }
                Emulator.nativeGetFrame(pixels);
                frame.setPixels(pixels, 0, Emulator.WIDTH, 0, 0, Emulator.WIDTH, Emulator.HEIGHT);
                gameView.drawFrame(frame);

                if (frames - lastRead >= 6) {
                    lastRead = frames;
                    raw.read();
                    GameState s = GameState.parse(raw, tracker);
                    latest = s;
                    CompanionView view = companion;
                    if (view != null) {
                        view.post(() -> view.setState(s));
                    }
                }
                if (track == null) {
                    // No audio clock: pace to ~60 fps.
                    long spent = (System.nanoTime() - start) / 1_000_000;
                    sleepQuietly(Math.max(0, 16 - spent));
                }
            }
            if (track != null) {
                track.release();
            }
            Emulator.nativeClose();
        }

        private void runCommand(int cmd) {
            if (cmd == CMD_SAVE) {
                toast(Emulator.nativeSaveState(quickState.getAbsolutePath()) ? "Saved" : "Couldn't save");
            } else if (cmd == CMD_LOAD) {
                toast(Emulator.nativeLoadState(quickState.getAbsolutePath()) ? "Loaded" : "Couldn't load");
            }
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
                        .setBufferSizeInBytes(Math.max(min, rate / 15 * 4))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();
            } catch (RuntimeException e) {
                return null;
            }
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

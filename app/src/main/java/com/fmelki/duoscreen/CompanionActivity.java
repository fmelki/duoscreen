package com.fmelki.duoscreen;

import android.app.Activity;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

/**
 * Fallback for devices whose second screen doesn't accept a Presentation:
 * the companion runs as its own activity launched on that display.
 */
public final class CompanionActivity extends Activity {
    static volatile CompanionActivity current;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        current = this;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        CompanionView view = new CompanionView(this);
        setContentView(view);
        MainActivity main = MainActivity.instance;
        if (main == null) {
            finish();
            return;
        }
        main.attachCompanion(view);
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            c.hide(WindowInsets.Type.systemBars());
            c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        MainActivity main = MainActivity.instance;
        if (main != null && main.handleKey(event)) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        MainActivity main = MainActivity.instance;
        if (main != null && main.handleMotion(event)) {
            return true;
        }
        return super.dispatchGenericMotionEvent(event);
    }

    @Override
    protected void onDestroy() {
        if (current == this) {
            current = null;
        }
        super.onDestroy();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        MainActivity main = MainActivity.instance;
        if (main != null) {
            main.onBackPressed();
        }
    }
}

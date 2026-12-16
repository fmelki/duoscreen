package com.fmelki.duoscreen;

import android.app.Presentation;
import android.os.Bundle;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowManager;

/** Shows the companion view on the second (bottom) display. */
final class CompanionPresentation extends Presentation {
    private final MainActivity activity;
    private CompanionView view;

    CompanionPresentation(MainActivity activity, Display display) {
        super(activity, display);
        this.activity = activity;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        view = new CompanionView(getContext());
        setContentView(view);
        activity.attachCompanion(view);
    }

    // When the bottom screen has focus, controller input arrives here: pass it to the game.
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        return activity.handleKey(event) || super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return activity.handleMotion(event) || super.dispatchGenericMotionEvent(event);
    }

    // Back on the bottom screen should behave like back on the game screen, not close the panel.
    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        activity.onBackPressed();
    }
}

package com.fmelki.duoscreen;

import android.app.Presentation;
import android.os.Bundle;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowManager;

/** Shows either the companion panel or the game itself on the second (bottom) display. */
final class CompanionPresentation extends Presentation {
    private final MainActivity activity;
    private final boolean showsGame;

    CompanionPresentation(MainActivity activity, Display display, boolean showsGame) {
        super(activity, display);
        this.activity = activity;
        this.showsGame = showsGame;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (showsGame) {
            GameView view = new GameView(getContext());
            setContentView(view);
            activity.attachGameView(view);
        } else {
            CompanionView view = new CompanionView(getContext());
            setContentView(view);
            activity.attachCompanion(view);
        }
    }

    // When this screen has focus, controller input arrives here: pass it to the game.
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        return activity.handleKey(event) || super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return activity.handleMotion(event) || super.dispatchGenericMotionEvent(event);
    }

    // Back here should behave like back on the main screen, not close this screen.
    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        activity.onBackPressed();
    }
}

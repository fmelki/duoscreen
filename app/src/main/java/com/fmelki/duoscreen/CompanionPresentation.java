package com.fmelki.duoscreen;

import android.app.Presentation;
import android.os.Bundle;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowManager;

/** Shows the companion panel, the game itself, or the transfer screen on the second display. */
final class CompanionPresentation extends Presentation {
    static final int KIND_PANEL = 0;
    static final int KIND_GAME = 1;
    static final int KIND_TRANSFER = 2;

    private final MainActivity activity;
    private final int kind;

    CompanionPresentation(MainActivity activity, Display display, int kind) {
        super(activity, display);
        this.activity = activity;
        this.kind = kind;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        if (kind == KIND_TRANSFER) {
            TransferScreen screen = new TransferScreen(getContext(), activity);
            setContentView(screen);
            activity.attachTransferScreen(screen);
        } else if (kind == KIND_GAME) {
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

package com.fmelki.duoscreen;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.MotionEvent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Shown on the second screen during a clear-data transfer: the linked first game,
 * with which-game-am-I-controlling status, the steps, and buttons to finish.
 */
final class TransferScreen extends FrameLayout {
    final GameView game;
    private final TextView status;

    TransferScreen(Context context, MainActivity activity) {
        super(context);
        float dp = context.getResources().getDisplayMetrics().density;
        setBackgroundColor(Color.BLACK);

        game = new GameView(context);
        game.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                activity.setControlPeer(true);
            }
            return true;
        });
        addView(game, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout bar = new LinearLayout(context);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xE6101317);
        int p = (int) (8 * dp);
        bar.setPadding(p, p, p, p);

        status = new TextView(context);
        status.setTextColor(0xFFF1F3F6);
        status.setTextSize(13);
        bar.addView(status, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        Button flip = new Button(context);
        flip.setText("Flip cable");
        flip.setOnClickListener(v -> activity.flipTransferCable());
        bar.addView(flip, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        Button done = new Button(context);
        done.setText("Done");
        done.setOnClickListener(v -> activity.endTransfer());
        bar.addView(done, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        addView(bar, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP));

        TextView steps = new TextView(context);
        steps.setTextColor(0xFFC9D1DB);
        steps.setTextSize(12);
        steps.setBackgroundColor(0xE6101317);
        steps.setPadding(p, p, p, p);
        steps.setText("Clear-data transfer, linked by a virtual cable:\n"
                + "• The Lost Age (other screen): start a new game, name your party, answer yes to transferring "
                + "data, and choose the cable method.\n"
                + "• Golden Sun 1 (here): on the title menu, press R, Left and Start together so Send appears, "
                + "pick your clear data, then choose the cable method.\n"
                + "• Tap a screen to choose which game your controller plays. "
                + "If nothing happens after both are waiting, tap Flip cable and try again.");
        LayoutParams stepsParams = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        addView(steps, stepsParams);

        setControllingPeer(false);
    }

    void setControllingPeer(boolean peer) {
        status.setTypeface(Typeface.DEFAULT_BOLD);
        status.setText(peer
                ? "Controller: Golden Sun 1. Tap the other screen to play The Lost Age."
                : "Controller: The Lost Age. Tap here to play Golden Sun 1.");
    }
}

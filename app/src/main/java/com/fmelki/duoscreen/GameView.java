package com.fmelki.duoscreen;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

/** Draws the game frame with crisp pixels. Shows the bigger picture only on wide screens. */
final class GameView extends SurfaceView implements SurfaceHolder.Callback {
    private final Object lock = new Object();
    private final Paint paint = new Paint();
    private final Rect src = new Rect();
    private final Rect dst = new Rect();
    private boolean ready;

    GameView(Context context) {
        super(context);
        getHolder().addCallback(this);
        paint.setFilterBitmap(false);
        setKeepScreenOn(true);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        // Tell Android this is ~60 fps content so the display picks a matching rhythm.
        try {
            holder.getSurface().setFrameRate(59.7275f, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
        } catch (RuntimeException ignored) {
            // Only a hint.
        }
        synchronized (lock) {
            ready = true;
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        synchronized (lock) {
            ready = false;
        }
    }

    /**
     * Called from the drawing thread. rows is how many game lines fill the height of a wide screen: 160 for the
     * biggest picture, more to show the game smaller. plain: the game has no scenery to extend here (intro, title,
     * file menus), so its own picture fills the height instead.
     */
    void drawFrame(Bitmap frame, int rows, boolean plain) {
        synchronized (lock) {
            if (!ready) {
                return;
            }
            SurfaceHolder holder = getHolder();
            Canvas c;
            try {
                c = holder.lockHardwareCanvas();
            } catch (RuntimeException e) {
                return;
            }
            if (c == null) {
                return;
            }
            try {
                int w = c.getWidth();
                int h = c.getHeight();
                int fw = frame.getWidth();
                int fh = frame.getHeight();
                float scale;
                if (w >= h * 1.6f && plain) {
                    fh = Emulator.HEIGHT;
                    fw = Math.min(fw, 2 * Math.round(fh * w / (float) h / 2));
                    scale = Math.min(w / (float) fw, h / (float) fh);
                } else if (w >= h * 1.6f) {
                    scale = Math.min(w / (float) fw, h / (float) Math.max(rows, fh));
                } else {
                    // On a squarer screen, extras would only shrink the picture: show the original part.
                    fw = Emulator.WIDTH;
                    fh = Emulator.HEIGHT;
                    scale = Math.min(w / (float) fw, h / (float) fh);
                }
                int left = (frame.getWidth() - fw) / 2;
                int top = (frame.getHeight() - fh) / 2;
                src.set(left, top, left + fw, top + fh);
                int dw = Math.round(fw * scale);
                int dh = Math.round(fh * scale);
                int x = (w - dw) / 2;
                int y = (h - dh) / 2;
                dst.set(x, y, x + dw, y + dh);
                c.drawColor(Color.BLACK);
                c.drawBitmap(frame, src, dst, paint);
            } finally {
                holder.unlockCanvasAndPost(c);
            }
        }
    }
}

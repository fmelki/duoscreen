package com.fmelki.duoscreen;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

/** Top screen: draws the 240x160 game frame scaled to fit, with crisp pixels. */
final class GameView extends SurfaceView implements SurfaceHolder.Callback {
    private final Object lock = new Object();
    private final Paint paint = new Paint();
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

    /** Called from the emulation thread. */
    void drawFrame(Bitmap frame) {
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
                float scale = Math.min(w / (float) Emulator.WIDTH, h / (float) Emulator.HEIGHT);
                int dw = Math.round(Emulator.WIDTH * scale);
                int dh = Math.round(Emulator.HEIGHT * scale);
                int x = (w - dw) / 2;
                int y = (h - dh) / 2;
                dst.set(x, y, x + dw, y + dh);
                c.drawColor(Color.BLACK);
                c.drawBitmap(frame, null, dst, paint);
            } finally {
                holder.unlockCanvasAndPost(c);
            }
        }
    }
}

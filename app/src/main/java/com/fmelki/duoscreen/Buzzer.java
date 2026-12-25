package com.fmelki.duoscreen;

import android.content.Context;
import android.media.AudioAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.InputDevice;

/** The short tick when a button on the panel is pressed. */
final class Buzzer {
    static final String[] LABELS = {"off", "light", "strong"};
    static final int DEFAULT = 1;

    // Counts as part of the game, so it doesn't depend on Android's own touch feedback setting.
    private final AudioAttributes game = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build();
    private final Vibrator motor;
    private final VibrationEffect light;
    private final VibrationEffect strong;

    Buzzer(Context context) {
        motor = find(context);
        if (motor == null) {
            light = null;
            strong = null;
        } else if (motor.areAllEffectsSupported(VibrationEffect.EFFECT_TICK, VibrationEffect.EFFECT_CLICK)
                == Vibrator.VIBRATION_EFFECT_SUPPORT_YES) {
            light = VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK);
            strong = VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK);
        } else {
            // A plain motor needs a moment to get going.
            boolean levels = motor.hasAmplitudeControl();
            light = VibrationEffect.createOneShot(18, levels ? 130 : VibrationEffect.DEFAULT_AMPLITUDE);
            strong = VibrationEffect.createOneShot(32, levels ? 255 : VibrationEffect.DEFAULT_AMPLITUDE);
        }
    }

    /** The device's own motor, or else one that belongs to its built-in controller. */
    private static Vibrator find(Context context) {
        Vibrator own = context.getSystemService(Vibrator.class);
        if (own != null && own.hasVibrator()) {
            return own;
        }
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice device = InputDevice.getDevice(id);
            if (device != null && device.getVibrator().hasVibrator()) {
                return device.getVibrator();
            }
        }
        return null;
    }

    void tick(int level) {
        if (motor != null && level > 0) {
            motor.vibrate(level == 1 ? light : strong, game);
        }
    }
}

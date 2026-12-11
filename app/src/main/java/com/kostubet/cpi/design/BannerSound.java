package com.kostubet.cpi.design;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.provider.Settings;
import java.io.IOException;

final class BannerSound {
    private static final int[] ONSET = {0, 144, 286, 428, 572, 860, 1004, 1146, 1288, 1432, 1716};
    private static final float[] ACCENT = {.51f, .63f, .56f, .69f, .82f, .59f, .53f, .70f, .75f, .65f, .94f};
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaPlayer playing;
    private Vibrator motor;
    private int note;
    private boolean finale;

    BannerSound(Context context) { this.context = context; }

    void play() {
        stop();
        if (Settings.System.getInt(context.getContentResolver(), Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0) {
            VibratorManager manager = context.getSystemService(VibratorManager.class);
            if (manager != null) {
                Vibrator vibrator = manager.getDefaultVibrator();
                if (vibrator.hasVibrator()) motor = vibrator;
            }
        }
        MediaPlayer player = new MediaPlayer();
        playing = player;
        player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
        player.setOnPreparedListener(prepared -> {
            if (playing == prepared) {
                try {
                    prepared.start();
                    main.post(clock);
                } catch (IllegalStateException unavailable) {
                    stop();
                }
            }
        });
        player.setOnCompletionListener(ended -> { if (playing == ended) stop(); });
        player.setOnErrorListener((failed, what, extra) -> {
            if (playing == failed) stop();
            return true;
        });
        try (AssetFileDescriptor asset = context.getAssets().openFd("cpi_winter.ogg")) {
            player.setDataSource(asset.getFileDescriptor(), asset.getStartOffset(), asset.getLength());
            player.prepareAsync();
        } catch (IOException | RuntimeException unavailable) {
            stop();
        }
    }

    private final Runnable clock = new Runnable() {
        @Override public void run() {
            if (playing == null || motor == null) return;
            try {
                int position = playing.getCurrentPosition();
                while (note < ONSET.length && position >= ONSET[note]) {
                    float strength = ACCENT[note];
                    if (position - ONSET[note] <= 45) {
                        motor.vibrate(VibrationEffect.createOneShot((long)(24 + strength * 26),
                                motor.hasAmplitudeControl() ? Math.round(200 * strength) : VibrationEffect.DEFAULT_AMPLITUDE));
                    }
                    note++;
                }
                if (!finale && position >= 1764) {
                    finale = true;
                    if (position < 1829 && motor.hasAmplitudeControl()) {
                        motor.vibrate(VibrationEffect.createWaveform(
                            new long[]{45,55,60,70,75,90,100,115},
                            new int[]{20,65,84,95,84,60,38,19}, -1));
                    }
                }
                if (!finale) {
                    int nextTarget = note < ONSET.length ? ONSET[note] : 1764;
                    long delay = Math.max(8L, Math.min(40L, nextTarget - position));
                    main.postDelayed(this, delay);
                }
            } catch (RuntimeException unavailable) {
                motor = null;
            }
        }
    };

    void stop() {
        main.removeCallbacksAndMessages(null);
        MediaPlayer player = playing;
        playing = null;
        note = 0;
        finale = false;
        if (player != null) player.release();
        if (motor != null) {
            try { motor.cancel(); } catch (RuntimeException unavailable) { }
            motor = null;
        }
    }
}

package com.kostubet.cpi.design;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

import java.util.Random;

final class Snowfall extends View {
    private static final ColorFilter LIGHT_FLAKES =
        new PorterDuffColorFilter(0xff777782, PorterDuff.Mode.SRC_IN);
    private static final int SPRITE_SIZE = 96;
    private static final float TWO_PI = (float) (Math.PI * 2);
    private static Bitmap[] sharedSprites;

    private final float density;
    private final Random random = new Random();
    private final Bitmap[] shapes;
    private final Flake[] flakes = new Flake[28];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF target = new RectF();
    private boolean running;
    private boolean dark;
    private boolean initialized;
    private long lastFrame;
    private float time;

    Snowfall(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        shapes = getSharedSprites();
        for (int i = 0; i < flakes.length; i++) flakes[i] = new Flake();
        setVisibility(INVISIBLE);
    }

    private static Bitmap[] getSharedSprites() {
        if (sharedSprites == null) {
            Bitmap[] created = new Bitmap[12];
            Random spriteRandom = new Random(65139L);
            for (int i = 0; i < created.length; i++) created[i] = sprite(spriteRandom);
            sharedSprites = created;
        }
        return sharedSprites;
    }

    void update(boolean enabled, boolean darkMode) {
        boolean next = enabled && ValueAnimator.areAnimatorsEnabled();
        boolean changed = dark != darkMode;
        dark = darkMode;
        if (next != running) {
            lastFrame = 0;
            running = next;
            setVisibility(next ? VISIBLE : INVISIBLE);
            changed = true;
        }
        if (next && changed) invalidate();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        initialized = false;
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!running || getWidth() == 0 || getHeight() == 0) return;
        long now = SystemClock.uptimeMillis();
        float elapsed = lastFrame == 0 ? 0f : Math.min(.05f, (now - lastFrame) / 1000f);
        lastFrame = now;
        time += elapsed;
        if (!initialized) {
            for (Flake flake : flakes) spawn(flake, true);
            initialized = true;
        }

        paint.setColorFilter(dark ? null : LIGHT_FLAKES);
        for (Flake flake : flakes) drawFlake(canvas, flake, elapsed);
        postInvalidateOnAnimation();
    }

    private void spawn(Flake flake, boolean initial) {
        float depth = random.nextFloat();
        flake.size = (2.4f + depth * 6.7f) * density;
        flake.speed = (19f + depth * 24f + random.nextFloat() * 8f) * density;
        flake.phase = random.nextFloat() * TWO_PI;
        flake.angle = random.nextFloat() * 360f;
        flake.turn = (random.nextFloat() - .5f) * 11f;
        flake.sprite = random.nextInt(shapes.length);
        flake.opacity = 46 + Math.round(depth * 82f) + random.nextInt(13);
        flake.x = getWidth() * random.nextFloat();
        flake.y = initial ? getHeight() * random.nextFloat() : -flake.size - density * random.nextFloat() * 38f;
    }

    private void drawFlake(Canvas canvas, Flake flake, float elapsed) {
        flake.y += flake.speed * elapsed;
        flake.angle += flake.turn * elapsed;
        if (flake.y > getHeight() + flake.size) {
            spawn(flake, false);
            return;
        }
        float x = flake.x + ((float) Math.sin(time * .57f + flake.phase) * 10f
            + (float) Math.sin(time * .21f + flake.phase * 2f) * 7f) * density;
        float distanceFromEdge = Math.min(flake.y, getHeight() - flake.y);
        float fade = Math.max(0f, Math.min(1f, distanceFromEdge / (32f * density)));
        int alpha = Math.round(flake.opacity * fade * (dark ? 1f : .68f));
        if (alpha <= 0) return;

        paint.setAlpha(alpha);
        float softness = 1f + .07f * (float) Math.sin(time * 1.15f + flake.phase);
        float horizontal = flake.size * softness;
        float vertical = flake.size / softness;
        target.set(x - horizontal, flake.y - vertical, x + horizontal, flake.y + vertical);
        int save = canvas.save();
        canvas.rotate(flake.angle, x, flake.y);
        canvas.drawBitmap(shapes[flake.sprite], null, target, paint);
        canvas.restoreToCount(save);
    }

    private static Bitmap sprite(Random random) {
        Bitmap bitmap = Bitmap.createBitmap(SPRITE_SIZE, SPRITE_SIZE, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        float middle = SPRITE_SIZE / 2f;
        float squash = .68f + random.nextFloat() * .23f;
        int points = 7;
        float[] x = new float[points];
        float[] y = new float[points];
        for (int i = 0; i < points; i++) {
            float angle = i * TWO_PI / points;
            float radius = 23f + random.nextFloat() * 10f;
            x[i] = middle + (float) Math.cos(angle) * radius;
            y[i] = middle + (float) Math.sin(angle) * radius * squash;
        }

        Path outline = new Path();
        outline.moveTo(x[0], y[0]);
        for (int i = 0; i < points; i++) {
            int before = (i + points - 1) % points;
            int next = (i + 1) % points;
            int after = (i + 2) % points;
            outline.cubicTo(
                x[i] + (x[next] - x[before]) / 6f, y[i] + (y[next] - y[before]) / 6f,
                x[next] - (x[after] - x[i]) / 6f, y[next] - (y[after] - y[i]) / 6f,
                x[next], y[next]);
        }
        outline.close();

        float blur = 4f + random.nextFloat() * 4f;
        paint.setColor(0x50e6e8f4);
        paint.setMaskFilter(new BlurMaskFilter(blur + 3f, BlurMaskFilter.Blur.NORMAL));
        canvas.drawPath(outline, paint);
        paint.setColor(Color.WHITE);
        paint.setMaskFilter(new BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL));
        canvas.drawPath(outline, paint);
        return bitmap;
    }

    private static final class Flake {
        int sprite;
        int opacity;
        float x;
        float y;
        float size;
        float speed;
        float phase;
        float angle;
        float turn;
    }
}

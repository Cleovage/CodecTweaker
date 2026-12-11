package com.lhdcprobe;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.drawable.DrawableCompat;

import com.google.android.material.color.MaterialColors;

/**
 * Smooth hardware-accelerated Material 3 Expressive radar scanning animation view.
 * Renders concentric sonar rings, a luminous rotating radar sweep wedge, expanding pulse ripples,
 * responsive frequency blips illuminated by the sweep, and a morphing ArchiveTune-style scalloped hub.
 */
public class CodecRadarView extends View {

    public static final int STATE_IDLE = 0;
    public static final int STATE_SCANNING = 1;
    public static final int STATE_CONNECTED = 2;

    private static final float[][] BLIPS = {
            {0.46f, 38f},
            {0.72f, 118f},
            {0.58f, 206f},
            {0.82f, 288f},
            {0.39f, 326f}
    };

    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint crosshairPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sweepPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint beamPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pulsePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint blipPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hubFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hubGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix sweepMatrix = new Matrix();
    private final Path hubPath = new Path();

    private Drawable centerIcon;
    private int state = STATE_IDLE;
    private boolean expressiveMode = true;

    private float sweepAngle = 0f;
    private float pulsePhase = 0f;
    private float breathPhase = 0f;

    private int colorPrimary;
    private int colorOnPrimary;
    private int colorTertiary;
    private int colorPrimaryContainer;
    private int colorOnPrimaryContainer;
    private int colorOutlineVariant;

    private ValueAnimator animator;
    private long lastFrameNs = 0L;

    public CodecRadarView(Context context) {
        super(context);
        init(context);
    }

    public CodecRadarView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public CodecRadarView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        expressiveMode = Config.isExpressiveUi(context);
        resolveThemeColors();

        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(dp(1.25f));

        crosshairPaint.setStyle(Paint.Style.STROKE);
        crosshairPaint.setStrokeWidth(dp(1f));

        sweepPaint.setStyle(Paint.Style.FILL);

        beamPaint.setStyle(Paint.Style.STROKE);
        beamPaint.setStrokeWidth(dp(2.2f));
        beamPaint.setStrokeCap(Paint.Cap.ROUND);

        pulsePaint.setStyle(Paint.Style.STROKE);
        pulsePaint.setStrokeWidth(dp(2f));

        blipPaint.setStyle(Paint.Style.FILL);
        hubFillPaint.setStyle(Paint.Style.FILL);
        hubGlowPaint.setStyle(Paint.Style.FILL);

        centerIcon = ContextCompat.getDrawable(context, R.drawable.ic_headphones);
        if (centerIcon != null) {
            centerIcon = DrawableCompat.wrap(centerIcon.mutate());
        }

        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(1000L);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> stepAnimation());
    }

    private void resolveThemeColors() {
        colorPrimary = MaterialColors.getColor(this,
                androidx.appcompat.R.attr.colorPrimary, 0xFF6750A4);
        colorOnPrimary = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorOnPrimary, Color.WHITE);
        colorTertiary = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorTertiary, 0xFF7D5260);
        colorPrimaryContainer = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorPrimaryContainer, 0xFFEADDFF);
        colorOnPrimaryContainer = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorOnPrimaryContainer, 0xFF21005D);
        colorOutlineVariant = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorOutlineVariant, 0xFFCAC4D0);
    }

    public void setExpressiveMode(boolean expressive) {
        this.expressiveMode = expressive;
        resolveThemeColors();
        invalidate();
    }

    public void setScanningState(int newState) {
        if (this.state == newState && animator != null && animator.isRunning()) return;
        this.state = newState;
        resolveThemeColors();
        updateAnimationLifecycle();
        invalidate();
    }

    public int getScanningState() {
        return state;
    }

    private void stepAnimation() {
        long now = System.nanoTime();
        float dt = lastFrameNs == 0L ? 0.016f : Math.min((now - lastFrameNs) / 1_000_000_000f, 0.05f);
        lastFrameNs = now;

        if (state == STATE_SCANNING) {
            // Smooth 145 deg/sec sweep + expanding sonar waves
            sweepAngle = (sweepAngle + 145f * dt) % 360f;
            pulsePhase = (pulsePhase + 0.55f * dt) % 1f;
            breathPhase = (breathPhase + 1.15f * dt) % 1f;
        } else if (state == STATE_CONNECTED) {
            sweepAngle = (sweepAngle + 28f * dt) % 360f;
            pulsePhase = (pulsePhase + 0.25f * dt) % 1f;
            breathPhase = (breathPhase + 0.45f * dt) % 1f;
        } else {
            pulsePhase = (pulsePhase + 0.18f * dt) % 1f;
            breathPhase = (breathPhase + 0.30f * dt) % 1f;
        }
        invalidate();
    }

    private void updateAnimationLifecycle() {
        if (animator == null) return;
        boolean shouldRun = isAttachedToWindow() && getVisibility() == VISIBLE;
        if (shouldRun) {
            if (!animator.isStarted()) {
                lastFrameNs = 0L;
                animator.start();
            }
        } else if (animator.isRunning()) {
            animator.cancel();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        resolveThemeColors();
        updateAnimationLifecycle();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (animator != null && animator.isRunning()) {
            animator.cancel();
        }
    }

    @Override
    protected void onVisibilityChanged(@NonNull View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        updateAnimationLifecycle();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        rebuildSweepShader(w / 2f, h / 2f);
    }

    private void rebuildSweepShader(float cx, float cy) {
        if (cx <= 0 || cy <= 0) return;
        int[] colors = new int[]{
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                ColorUtils.setAlphaComponent(colorTertiary, 38),
                ColorUtils.setAlphaComponent(colorPrimary, 108),
                ColorUtils.setAlphaComponent(colorPrimary, 175)
        };
        float[] positions = new float[]{0f, 0.56f, 0.78f, 0.95f, 1f};
        sweepPaint.setShader(new SweepGradient(cx, cy, colors, positions));
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float cx = w / 2f;
        float cy = h / 2f;
        float maxR = Math.min(w, h) / 2f - dp(6f);
        if (maxR <= dp(24f)) return;

        // 1. Subtle ambient radial backdrop halo
        int haloAlpha = state == STATE_SCANNING ? 48 : (state == STATE_CONNECTED ? 42 : 24);
        hubGlowPaint.setShader(new RadialGradient(
                cx, cy, maxR,
                new int[]{
                        ColorUtils.setAlphaComponent(colorPrimary, haloAlpha),
                        ColorUtils.setAlphaComponent(colorTertiary, haloAlpha / 2),
                        Color.TRANSPARENT
                },
                new float[]{0f, 0.55f, 1f},
                Shader.TileMode.CLAMP
        ));
        canvas.drawCircle(cx, cy, maxR, hubGlowPaint);

        // 2. Subtle crosshair axes (radar reticle)
        crosshairPaint.setColor(ColorUtils.setAlphaComponent(colorOutlineVariant,
                state == STATE_SCANNING ? 95 : 55));
        canvas.drawLine(cx - maxR, cy, cx + maxR, cy, crosshairPaint);
        canvas.drawLine(cx, cy - maxR, cx, cy + maxR, crosshairPaint);

        // 3. Concentric radar range rings
        int rings = 4;
        for (int i = 1; i <= rings; i++) {
            float r = maxR * (i / (float) rings);
            int alpha = i == rings
                    ? (state == STATE_SCANNING ? 120 : 75)
                    : (state == STATE_SCANNING ? 85 : 50);
            ringPaint.setColor(ColorUtils.setAlphaComponent(
                    i == rings ? colorPrimary : colorOutlineVariant, alpha));
            canvas.drawCircle(cx, cy, r, ringPaint);
        }

        // 4. Expanding sonar pulse ripples
        int pulseCount = state == STATE_SCANNING ? 3 : 2;
        for (int i = 0; i < pulseCount; i++) {
            float p = (pulsePhase + i / (float) pulseCount) % 1f;
            // Ease-out cubic for natural ripple deceleration
            float eased = 1f - (1f - p) * (1f - p) * (1f - p);
            float r = maxR * (0.24f + 0.76f * eased);
            int maxAlpha = state == STATE_SCANNING ? 150 : (state == STATE_CONNECTED ? 95 : 55);
            int alpha = (int) (maxAlpha * (1f - p));
            pulsePaint.setStrokeWidth(dp(state == STATE_SCANNING ? 2.2f : 1.5f) * (1f - 0.4f * p));
            pulsePaint.setColor(ColorUtils.setAlphaComponent(
                    i % 2 == 0 ? colorPrimary : colorTertiary, alpha));
            canvas.drawCircle(cx, cy, r, pulsePaint);
        }

        // 5. Rotating radar sweep wedge & leading edge beam during active scanning
        if (state == STATE_SCANNING) {
            if (sweepPaint.getShader() == null) {
                rebuildSweepShader(cx, cy);
            }
            sweepMatrix.reset();
            sweepMatrix.setRotate(sweepAngle, cx, cy);
            sweepPaint.getShader().setLocalMatrix(sweepMatrix);
            canvas.drawCircle(cx, cy, maxR, sweepPaint);

            // Crisp luminous leading beam at sweepAngle
            double rad = Math.toRadians(sweepAngle);
            float ex = cx + (float) Math.cos(rad) * maxR;
            float ey = cy + (float) Math.sin(rad) * maxR;
            beamPaint.setColor(ColorUtils.setAlphaComponent(colorPrimary, 230));
            canvas.drawLine(cx, cy, ex, ey, beamPaint);

            // Responsive frequency echo blips illuminated as sweep passes over them
            for (float[] blip : BLIPS) {
                float br = maxR * blip[0];
                float ba = blip[1];
                float delta = (sweepAngle - ba + 360f) % 360f;
                if (delta < 120f) {
                    float intensity = 1f - (delta / 120f);
                    float glow = intensity * intensity;
                    double bRad = Math.toRadians(ba);
                    float bx = cx + (float) Math.cos(bRad) * br;
                    float by = cy + (float) Math.sin(bRad) * br;

                    blipPaint.setColor(ColorUtils.setAlphaComponent(colorPrimary, (int) (70 * glow)));
                    canvas.drawCircle(bx, by, dp(8.5f) * (0.7f + 0.5f * glow), blipPaint);

                    blipPaint.setColor(ColorUtils.setAlphaComponent(colorPrimary, (int) (245 * glow)));
                    canvas.drawCircle(bx, by, dp(3.5f), blipPaint);
                }
            }
        }

        // 6. Central ArchiveTune-inspired expressive scalloped hub (or crisp circle in Classic)
        float breath = (float) Math.sin(breathPhase * Math.PI * 2.0);
        float baseHubR = maxR * 0.28f;
        float hubR = baseHubR * (1f + (state == STATE_SCANNING ? 0.055f : 0.025f) * breath);

        hubFillPaint.setColor(state == STATE_SCANNING ? colorPrimary : colorPrimaryContainer);
        if (expressiveMode) {
            buildScallopedCookiePath(hubPath, cx, cy, hubR, 10,
                    hubR * 0.085f, state == STATE_SCANNING ? sweepAngle * 0.35f : breath * 8f);
            canvas.drawPath(hubPath, hubFillPaint);
        } else {
            canvas.drawCircle(cx, cy, hubR, hubFillPaint);
        }

        // 7. Center headphones vector icon
        if (centerIcon != null) {
            int iconHalf = (int) (hubR * 0.56f);
            DrawableCompat.setTint(centerIcon,
                    state == STATE_SCANNING ? colorOnPrimary : colorOnPrimaryContainer);
            centerIcon.setBounds(
                    (int) (cx - iconHalf),
                    (int) (cy - iconHalf),
                    (int) (cx + iconHalf),
                    (int) (cy + iconHalf)
            );
            centerIcon.draw(canvas);
        }
    }

    /**
     * Builds a smooth M3 Expressive / ArchiveTune scalloped "cookie" polygon using polar harmonics.
     */
    private void buildScallopedCookiePath(Path out, float cx, float cy, float radius,
                                          int lobes, float amplitude, float rotationDeg) {
        out.reset();
        int steps = 96;
        double rotRad = Math.toRadians(rotationDeg);
        for (int i = 0; i <= steps; i++) {
            double theta = (i / (double) steps) * Math.PI * 2.0;
            double r = radius + amplitude * Math.cos(lobes * (theta - rotRad));
            float x = cx + (float) (r * Math.cos(theta));
            float y = cy + (float) (r * Math.sin(theta));
            if (i == 0) out.moveTo(x, y);
            else out.lineTo(x, y);
        }
        out.close();
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}

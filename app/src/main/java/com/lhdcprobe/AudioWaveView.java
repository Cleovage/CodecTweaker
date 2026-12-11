package com.lhdcprobe;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.google.android.material.color.MaterialColors;

/**
 * ArchiveTune-inspired expressive squiggly sinusoidal waveform bar.
 * Flows smoothly like a live hi-res audio signal when connected, and rests gently when idle.
 */
public class AudioWaveView extends View {

    private final Paint wavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path wavePath = new Path();

    private boolean active = false;
    private float phase = 0f;
    private ValueAnimator animator;

    public AudioWaveView(Context context) {
        super(context);
        init();
    }

    public AudioWaveView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public AudioWaveView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        wavePaint.setStyle(Paint.Style.STROKE);
        wavePaint.setStrokeCap(Paint.Cap.ROUND);
        wavePaint.setStrokeJoin(Paint.Join.ROUND);
        wavePaint.setStrokeWidth(dp(2.6f));

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        trackPaint.setStrokeWidth(dp(2f));

        animator = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2.0));
        animator.setDuration(1400L);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            phase = (float) a.getAnimatedValue();
            invalidate();
        });
    }

    public void setActive(boolean live) {
        if (this.active == live) return;
        this.active = live;
        updateAnimator();
        invalidate();
    }

    private void updateAnimator() {
        if (animator == null) return;
        boolean run = active && isAttachedToWindow() && getVisibility() == VISIBLE;
        if (run && !animator.isRunning()) {
            animator.start();
        } else if (!run && animator.isRunning()) {
            animator.cancel();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateAnimator();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (animator != null && animator.isRunning()) animator.cancel();
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        int onContainer = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorOnPrimaryContainer, 0xFF21005D);
        int primary = MaterialColors.getColor(this,
                androidx.appcompat.R.attr.colorPrimary, 0xFF6750A4);

        float cy = h / 2f;
        float pad = dp(4f);
        float usableW = w - pad * 2f;
        if (usableW <= 0) return;

        // Subtle baseline track
        trackPaint.setColor(ColorUtils.setAlphaComponent(onContainer, 45));
        canvas.drawLine(pad, cy, w - pad, cy, trackPaint);

        // Squiggly audio wave
        float amp = active ? Math.min(h * 0.34f, dp(5.5f)) : dp(1.2f);
        float wavelength = dp(20f);
        wavePaint.setColor(active ? primary : ColorUtils.setAlphaComponent(onContainer, 120));

        wavePath.reset();
        int steps = Math.max(24, (int) (usableW / dp(2.5f)));
        for (int i = 0; i <= steps; i++) {
            float t = i / (float) steps;
            float x = pad + t * usableW;
            // Taper amplitude smoothly at left and right edges (ArchiveTune style)
            float envelope = (float) Math.sin(t * Math.PI);
            float y = cy + (float) Math.sin((x / wavelength) * Math.PI * 2.0 - phase) * amp * envelope;
            if (i == 0) wavePath.moveTo(x, y);
            else wavePath.lineTo(x, y);
        }
        canvas.drawPath(wavePath, wavePaint);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}

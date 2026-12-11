package com.lhdcprobe;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.google.android.material.color.MaterialColors;

/**
 * ArchiveTune-inspired ambient tonal mesh gradient backdrop for hero cards.
 * Uses dynamic Material 3 theme color containers to paint soft luminous color orbs
 * that gently drift when Expressive mode is active.
 */
public class ExpressiveHeroBackdropView extends View {

    private final Paint orbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int colorPrimaryContainer;
    private int colorTertiaryContainer;
    private int colorSecondaryContainer;
    private int colorPrimary;

    private boolean expressive = true;
    private boolean liveActive = false;
    private float phase = 0f;
    private ValueAnimator animator;

    public ExpressiveHeroBackdropView(Context context) {
        super(context);
        init(context);
    }

    public ExpressiveHeroBackdropView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public ExpressiveHeroBackdropView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        expressive = Config.isExpressiveUi(context);
        resolveColors();
        animator = ValueAnimator.ofFloat(0f, (float) (Math.PI * 2.0));
        animator.setDuration(9000L);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            phase = (float) a.getAnimatedValue();
            invalidate();
        });
    }

    private void resolveColors() {
        colorPrimaryContainer = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorPrimaryContainer, 0xFFEADDFF);
        colorTertiaryContainer = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorTertiaryContainer, 0xFFFFD8E4);
        colorSecondaryContainer = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorSecondaryContainer, 0xFFE8DEF8);
        colorPrimary = MaterialColors.getColor(this,
                androidx.appcompat.R.attr.colorPrimary, 0xFF6750A4);
    }

    public void setExpressiveMode(boolean enabled) {
        this.expressive = enabled;
        resolveColors();
        updateAnimator();
        invalidate();
    }

    public void setLiveActive(boolean active) {
        if (this.liveActive == active) return;
        this.liveActive = active;
        updateAnimator();
        invalidate();
    }

    private void updateAnimator() {
        if (animator == null) return;
        boolean run = expressive && isAttachedToWindow() && getVisibility() == VISIBLE;
        if (run && !animator.isRunning()) {
            animator.start();
        } else if (!run && animator.isRunning()) {
            animator.cancel();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        resolveColors();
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

        // Base fill
        canvas.drawColor(expressive ? colorPrimaryContainer : colorSecondaryContainer);
        if (!expressive) return;

        float sin = (float) Math.sin(phase);
        float cos = (float) Math.cos(phase);

        // Orb 1: Tertiary lush glow top-right
        float x1 = w * (0.86f + 0.08f * cos);
        float y1 = h * (0.18f + 0.10f * sin);
        float r1 = Math.max(w, h) * 0.68f;
        orbPaint.setShader(new RadialGradient(
                x1, y1, r1,
                new int[]{
                        ColorUtils.setAlphaComponent(colorTertiaryContainer, liveActive ? 215 : 160),
                        Color.TRANSPARENT
                },
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, orbPaint);

        // Orb 2: Primary accent glow bottom-left
        float x2 = w * (0.14f - 0.07f * sin);
        float y2 = h * (0.88f + 0.06f * cos);
        float r2 = Math.max(w, h) * 0.58f;
        orbPaint.setShader(new RadialGradient(
                x2, y2, r2,
                new int[]{
                        ColorUtils.setAlphaComponent(colorPrimary, liveActive ? 72 : 42),
                        Color.TRANSPARENT
                },
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, orbPaint);
    }
}

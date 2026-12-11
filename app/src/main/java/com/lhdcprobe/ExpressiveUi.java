package com.lhdcprobe;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.shape.CornerFamily;
import com.google.android.material.shape.ShapeAppearanceModel;

/**
 * Material 3 Expressive + ArchiveTune UI styling & spring motion helpers.
 * Supports seamless switching between Material 3 Expressive mode (asymmetric segmented cards,
 * expressive typography, squircle icon badges, spring physics) and Classic M3 mode.
 */
public final class ExpressiveUi {

    private ExpressiveUi() {
    }

    /** Applies the selected Expressive or Classic theme before super.onCreate / setContentView. */
    public static void applyTheme(Activity activity) {
        if (Config.isExpressiveUi(activity)) {
            activity.setTheme(R.style.Theme_SoundAssistant_Expressive);
        } else {
            activity.setTheme(R.style.Theme_SoundAssistant_Classic);
        }
    }

    /**
     * Applies ArchiveTune-style asymmetric segmented corners to a stacked card group:
     * Top card has large top corners and tight bottom corners; middle cards have tight corners;
     * bottom card has tight top corners and large bottom corners.
     * In Classic mode, applies standard uniform corners.
     */
    public static void applySegmentedShape(MaterialCardView card, int index, int total, boolean expressive) {
        if (card == null || total <= 0) return;
        Context c = card.getContext();
        float outer = dp(c, expressive ? 26f : 14f);
        float inner = dp(c, expressive ? 6f : 14f);

        float tl = (index == 0) ? outer : inner;
        float tr = (index == 0) ? outer : inner;
        float bl = (index == total - 1) ? outer : inner;
        float br = (index == total - 1) ? outer : inner;

        ShapeAppearanceModel model = ShapeAppearanceModel.builder()
                .setTopLeftCorner(CornerFamily.ROUNDED, tl)
                .setTopRightCorner(CornerFamily.ROUNDED, tr)
                .setBottomLeftCorner(CornerFamily.ROUNDED, bl)
                .setBottomRightCorner(CornerFamily.ROUNDED, br)
                .build();
        card.setShapeAppearanceModel(model);
    }

    /** Applies uniform expressive or classic card radius. */
    public static void applyCardShape(MaterialCardView card, float expressiveDp, float classicDp, boolean expressive) {
        if (card == null) return;
        card.setRadius(dp(card.getContext(), expressive ? expressiveDp : classicDp));
    }

    /** Applies ArchiveTune-style tonal squircle background to a leading icon container. */
    public static void styleIconBadge(View view, int bgColorAttr, boolean expressive) {
        if (view == null) return;
        int color = MaterialColors.getColor(view, bgColorAttr, 0xFFEADDFF);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(view.getContext(), expressive ? 14f : 10f));
        view.setBackground(gd);
    }

    /** Applies a pill background with the given Material theme color attribute. */
    public static void stylePill(View view, int bgColorAttr) {
        if (view == null) return;
        int color = MaterialColors.getColor(view, bgColorAttr, 0xFFEADDFF);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(dp(view.getContext(), 999f));
        view.setBackground(gd);
    }

    /**
     * Attaches tactile Material 3 Expressive spring press physics (gentle scale down on press,
     * bouncy overshoot recovery on release). No-op in Classic mode.
     */
    public static void attachSpringPress(View v, boolean expressive) {
        if (v == null || !expressive) return;
        v.setOnTouchListener((view, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                view.animate()
                        .scaleX(0.97f)
                        .scaleY(0.97f)
                        .setDuration(110)
                        .setInterpolator(new DecelerateInterpolator())
                        .start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                view.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(240)
                        .setInterpolator(new OvershootInterpolator(2.2f))
                        .start();
            }
            return false;
        });
    }

    /** Staggered entrance animation for direct children in Expressive mode. */
    public static void animateEntrance(ViewGroup container, boolean expressive) {
        if (container == null || !expressive) return;
        float offset = dp(container.getContext(), 18f);
        int count = container.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = container.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            child.setAlpha(0f);
            child.setTranslationY(offset);
            child.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(Math.min(i * 45L, 260L))
                    .setDuration(320L)
                    .setInterpolator(new DecelerateInterpolator(2.2f))
                    .start();
        }
    }

    public static float dp(Context c, float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics());
    }

    public static int dpInt(Context c, float v) {
        return Math.round(dp(c, v));
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.ui;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.animation.TimeInterpolator;
import android.transition.ChangeBounds;
import android.transition.Fade;
import android.transition.TransitionManager;
import android.transition.TransitionSet;
import android.view.View;
import android.view.ViewGroup;
import com.google.android.material.motion.MotionUtils;
import io.github.miam1ku.mibandoplusbridge.R;

/** Motion for app-owned surfaces. Material widgets retain their built-in feedback. */
public final class BridgeMotion {
    private BridgeMotion() {}

    public static boolean enabled() {
        return ValueAnimator.areAnimatorsEnabled();
    }

    static void activityTransitions(Activity activity) {
        activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN,
                R.anim.bridge_page_enter, 0);
        activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE,
                0, R.anim.bridge_page_exit);
    }

    public static void reset(View view) {
        view.animate().cancel();
        view.setAlpha(1f);
        view.setTranslationY(0f);
        view.setScaleX(1f);
        view.setScaleY(1f);
    }

    /** A subtle reveal for switching between peer destinations. No directional implication. */
    public static void revealTab(View view) {
        if (!enabled() || !view.isLaidOut()) return;
        view.setAlpha(0f);
        view.setScaleX(.99f);
        view.setScaleY(.99f);
        view.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(duration(view, com.google.android.material.R.attr.motionDurationMedium2, 300))
                .setInterpolator(decelerate(view)).start();
    }

    static void resizeSection(ViewGroup parent, View content, boolean opening) {
        if (!enabled() || !parent.isLaidOut()) {
            if (parent.isLaidOut()) TransitionManager.endTransitions(parent);
            return;
        }
        var resize = new ChangeBounds();
        var fade = new Fade(opening ? Fade.IN : Fade.OUT);
        fade.addTarget(content);
        fade.setDuration(duration(content, com.google.android.material.R.attr.motionDurationShort3, 150));
        var transition = new TransitionSet().addTransition(resize).addTransition(fade);
        resize.setDuration(duration(content, com.google.android.material.R.attr.motionDurationMedium2, 300));
        transition.setInterpolator(standard(content));
        TransitionManager.beginDelayedTransition(parent, transition);
    }

    public static void settleRow(View row, float offset) {
        if (!enabled() || offset == 0f) return;
        row.setTranslationY(offset);
        row.animate().translationY(0f)
                .setDuration(duration(row, com.google.android.material.R.attr.motionDurationMedium1, 250))
                .setInterpolator(standard(row)).start();
    }

    static void statusChanged(View status) {
        status.animate().cancel();
        status.setAlpha(1f);
        if (!enabled() || !status.isShown() || !status.isLaidOut()) return;
        status.setAlpha(.65f);
        status.animate().alpha(1f)
                .setDuration(duration(status, com.google.android.material.R.attr.motionDurationShort3, 150))
                .setInterpolator(decelerate(status)).start();
    }

    private static int duration(View view, int attr, int fallback) {
        return MotionUtils.resolveThemeDuration(view.getContext(), attr, fallback);
    }

    private static TimeInterpolator decelerate(View view) {
        return MotionUtils.resolveThemeInterpolator(view.getContext(),
                com.google.android.material.R.attr.motionEasingStandardDecelerateInterpolator,
                com.google.android.material.animation.AnimationUtils.LINEAR_OUT_SLOW_IN_INTERPOLATOR);
    }

    private static TimeInterpolator standard(View view) {
        return MotionUtils.resolveThemeInterpolator(view.getContext(),
                com.google.android.material.R.attr.motionEasingStandardInterpolator,
                com.google.android.material.animation.AnimationUtils.FAST_OUT_SLOW_IN_INTERPOLATOR);
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.ui;

import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.content.res.TypedArray;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.android.material.R;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.bottomnavigation.BottomNavigationView;

/**
 * Shared Material 3 layout for every bridge screen.
 * Pages read top to bottom: status, next step, features, help, management, advanced.
 */
public final class BridgeScreen {
    private static final int ATTR_COLOR_PRIMARY = androidx.appcompat.R.attr.colorPrimary;
    private static final int ATTR_COLOR_ERROR = androidx.appcompat.R.attr.colorError;
    private static final int ATTR_BORDERLESS_BUTTON_STYLE =
            androidx.appcompat.R.attr.borderlessButtonStyle;

    /** Colour role of a chip, notice card, or status line. */
    public enum Tone { POSITIVE, ACTIVE, NEUTRAL, ATTENTION }

    /** Position of a setup step relative to the current one. */
    public enum StepState { DONE, CURRENT, LATER }

    public final LinearLayout body;
    private final AppCompatActivity activity;
    private final LinearLayout root;
    private final MaterialToolbar toolbar;
    private final ScrollView scroll;

    private BridgeScreen(AppCompatActivity activity, LinearLayout root, MaterialToolbar toolbar,
            ScrollView scroll, LinearLayout body) {
        this.activity = activity;
        this.root = root;
        this.toolbar = toolbar;
        this.scroll = scroll;
        this.body = body;
    }

    public static BridgeScreen attach(AppCompatActivity activity, String title, boolean back) {
        BridgeMotion.activityTransitions(activity);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(color(activity, R.attr.colorSurface));
        MaterialToolbar toolbar = new MaterialToolbar(activity);
        toolbar.setTitle(title);
        toolbar.setTitleTextAppearance(activity, R.style.TextAppearance_Material3_TitleLarge);
        toolbar.setTitleTextColor(color(activity, R.attr.colorOnSurface));
        toolbar.setMinimumHeight(dp(activity, 64));
        toolbar.setTitleCentered(false);
        if (back) {
            toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
            toolbar.setNavigationIconTint(color(activity, R.attr.colorOnSurface));
            toolbar.setNavigationContentDescription("返回");
            toolbar.setNavigationOnClickListener(view -> activity.finish());
        }
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));
        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        int gutter = dp(activity, 16);
        body.setPadding(gutter, dp(activity, 4), gutter, dp(activity, 24));
        android.widget.FrameLayout content = new android.widget.FrameLayout(activity);
        content.addView(body, new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        content.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int outer = Math.max(0, ((right - left) - dp(activity, 680)) / 2);
            if (content.getPaddingLeft() != outer) content.setPadding(outer, 0, outer, 0);
        });
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        activity.setContentView(root);
        return new BridgeScreen(activity, root, toolbar, scroll, body);
    }

    public void setTitle(String title) { toolbar.setTitle(title); }

    public ScrollView scroll() { return scroll; }

    public BottomNavigationView addBottomNavigation() {
        BottomNavigationView navigation = new BottomNavigationView(activity);
        int fill = color(activity, R.attr.colorSurfaceContainer);
        navigation.setBackgroundColor(fill);
        navigation.setElevation(0);
        navigation.setItemActiveIndicatorColor(ColorStateList.valueOf(color(activity, R.attr.colorSecondaryContainer)));
        int[][] states = {{android.R.attr.state_checked}, {}};
        navigation.setItemIconTintList(new ColorStateList(states, new int[]{
                color(activity, R.attr.colorOnSecondaryContainer), color(activity, R.attr.colorOnSurfaceVariant)}));
        navigation.setItemTextColor(new ColorStateList(states, new int[]{
                color(activity, R.attr.colorOnSurface), color(activity, R.attr.colorOnSurfaceVariant)}));
        navigation.setLabelVisibilityMode(BottomNavigationView.LABEL_VISIBILITY_LABELED);
        navigation.setItemHorizontalTranslationEnabled(false);
        root.addView(navigation, new LinearLayout.LayoutParams(-1, -2));
        return navigation;
    }

    // ---- text ----

    public TextView heading(String value) {
        return heading(body, value);
    }

    /** Section label above a group of cards. */
    public TextView heading(LinearLayout parent, String value) {
        TextView text = label(parent, value, 14, true);
        text.setAccessibilityHeading(true);
        text.setTextColor(color(activity, ATTR_COLOR_PRIMARY));
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) text.getLayoutParams();
        params.topMargin = dp(activity, 16);
        params.leftMargin = dp(activity, 4);
        return text;
    }

    public TextView overline(LinearLayout parent, String value) {
        TextView text = label(parent, value, 12, true);
        text.setTextColor(color(activity, R.attr.colorOnSurfaceVariant));
        text.setLetterSpacing(0.04f);
        return text;
    }

    public TextView title(LinearLayout parent, String value) {
        return label(parent, value, 22, true);
    }

    public TextView displayTitle(LinearLayout parent, String value) {
        TextView title = label(parent, value, 28, true);
        title.setAccessibilityHeading(true);
        return title;
    }

    public TextView bodyText(String value) {
        return bodyText(body, value);
    }

    public TextView bodyText(LinearLayout parent, String value) {
        return label(parent, value, 16, false);
    }

    public TextView caption(String value) {
        return caption(body, value);
    }

    public TextView caption(LinearLayout parent, String value) {
        TextView text = label(parent, value, 14, false);
        muted(text);
        return text;
    }

    public void muted(TextView text) {
        text.setTextColor(color(activity, R.attr.colorOnSurfaceVariant));
    }

    /** Colours a status line with the tone's foreground role. */
    public void setTone(TextView text, Tone tone) {
        text.setTextColor(foreground(tone));
    }

    // ---- containers ----

    public LinearLayout card() {
        return card(body);
    }

    public LinearLayout card(LinearLayout parent) {
        return cardWith(parent, color(activity, R.attr.colorSurfaceContainerLow));
    }

    /** Elevated tonal role used only for the overview highlight card. */
    public LinearLayout highlight(LinearLayout parent) {
        return cardWith(parent, color(activity, R.attr.colorPrimaryContainer));
    }

    /** Card with a small title. Returns the inner layout. */
    public LinearLayout section(String title) {
        heading(title);
        return card();
    }

    /** Tinted card for something the user can act on now. */
    public LinearLayout noticeCard(Tone tone) {
        LinearLayout inner = cardWith(body, background(tone));
        inner.setTag(tone);
        return inner;
    }

    /** Collapsible block. The returned layout starts hidden. */
    public LinearLayout expander(String title) {
        return expander(body, title, null);
    }

    public LinearLayout expander(LinearLayout parent, String title, Runnable onOpen) {
        MaterialButton toggle = new MaterialButton(activity, null, ATTR_BORDERLESS_BUTTON_STYLE);
        toggle.setAllCaps(false);
        toggle.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        toggle.setMinHeight(dp(activity, 48));
        toggle.setText("▸  " + title);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setVisibility(View.GONE);
        toggle.setOnClickListener(view -> {
            boolean open = content.getVisibility() != View.VISIBLE;
            BridgeMotion.resizeSection(parent, content, open);
            content.setVisibility(open ? View.VISIBLE : View.GONE);
            toggle.setText((open ? "▾  " : "▸  ") + title);
            if (open && onOpen != null) onOpen.run();
        });
        parent.addView(toggle, new LinearLayout.LayoutParams(-1, -2));
        parent.addView(content, new LinearLayout.LayoutParams(-1, -2));
        return content;
    }

    // ---- small widgets ----

    /** Rounded status label. */
    public TextView chip(LinearLayout parent, String text, Tone tone) {
        TextView chip = new TextView(activity);
        chip.setTextSize(13);
        chip.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        int h = dp(activity, 12);
        int v = dp(activity, 4);
        chip.setPadding(h, v, h, v);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
        params.bottomMargin = dp(activity, 12);
        parent.addView(chip, params);
        setChip(chip, text, tone);
        return chip;
    }

    public void setChip(TextView chip, String text, Tone tone) {
        boolean changed = !android.text.TextUtils.equals(chip.getText(), text) || chip.getTag() != tone;
        if (!changed) return;
        chip.setTag(tone);
        chip.setText(text);
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(activity, 999));
        shape.setColor(background(tone));
        chip.setBackground(shape);
        chip.setTextColor(onBackground(tone));
        BridgeMotion.statusChanged(chip);
    }

    /** One line of a setup checklist: ✓ done, ● current, ○ later. */
    public TextView stepRow(LinearLayout parent, int index, String title, StepState state) {
        TextView row = label(parent, "", 15, false);
        ((LinearLayout.LayoutParams) row.getLayoutParams()).bottomMargin = dp(activity, 6);
        setStep(row, index, title, state);
        return row;
    }

    public void setStep(TextView row, int index, String title, StepState state) {
        String mark = switch (state) {
            case DONE -> "✓";
            case CURRENT -> "●";
            case LATER -> "○";
        };
        row.setText(mark + "  " + index + ". " + title);
        row.setTypeface(state == StepState.CURRENT
                ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
        row.setTextColor(state == StepState.CURRENT ? color(activity, ATTR_COLOR_PRIMARY)
                : color(activity, R.attr.colorOnSurfaceVariant));
    }

    /** Switch with a caption under it. Returns the switch. */
    public MaterialSwitch switchRow(LinearLayout parent, String title, String caption) {
        MaterialSwitch toggle = new MaterialSwitch(activity);
        toggle.setText(title);
        toggle.setTextSize(16);
        toggle.setTextColor(color(activity, R.attr.colorOnSurface));
        toggle.setMinHeight(dp(activity, 48));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(activity, 4);
        parent.addView(toggle, params);
        if (caption != null && !caption.isEmpty()) caption(parent, caption);
        return toggle;
    }

    // ---- buttons ----

    public MaterialButton filled(String title, Runnable action) {
        return filled(body, title, action);
    }

    public MaterialButton outlined(String title, Runnable action) {
        return outlined(body, title, action);
    }

    public MaterialButton textButton(String title, Runnable action) {
        return textButton(body, title, action);
    }

    public MaterialButton filled(LinearLayout parent, String title, Runnable action) {
        return material(parent, title, R.attr.materialButtonStyle, action);
    }

    public MaterialButton outlined(LinearLayout parent, String title, Runnable action) {
        return material(parent, title, R.attr.materialButtonOutlinedStyle, action);
    }

    public MaterialButton textButton(LinearLayout parent, String title, Runnable action) {
        return material(parent, title, ATTR_BORDERLESS_BUTTON_STYLE, action);
    }

    /** Outlined button in the error role for removal. */
    public MaterialButton dangerOutlined(LinearLayout parent, String title, Runnable action) {
        MaterialButton button = outlined(parent, title, action);
        int error = color(activity, ATTR_COLOR_ERROR);
        button.setTextColor(error);
        button.setStrokeColor(ColorStateList.valueOf(error));
        return button;
    }

    public MaterialButton navRow(String title, Runnable action) {
        return navRow(body, title, action);
    }

    /** Full-width list row with a trailing chevron. */
    public MaterialButton navRow(LinearLayout parent, String title, Runnable action) {
        MaterialButton button = new MaterialButton(activity, null, ATTR_BORDERLESS_BUTTON_STYLE);
        button.setText(title);
        button.setIconResource(io.github.miam1ku.mibandoplusbridge.R.drawable.ic_bridge_chevron);
        button.setIconTint(ColorStateList.valueOf(color(activity, R.attr.colorOnSurfaceVariant)));
        button.setIconGravity(MaterialButton.ICON_GRAVITY_END);
        button.setAllCaps(false);
        button.setTextColor(color(activity, R.attr.colorOnSurface));
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        button.setMinHeight(dp(activity, 52));
        button.setInsetTop(0);
        button.setInsetBottom(0);
        button.setCornerRadius(dp(activity, 12));
        button.setOnClickListener(view -> action.run());
        parent.addView(button, new LinearLayout.LayoutParams(-1, -2));
        return button;
    }

    /** Material list item with an optional leading icon and supporting text. */
    public void destination(LinearLayout parent, int iconId, String title, String detail, Runnable action) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(activity, 68));
        row.setPaddingRelative(dp(activity, 8), dp(activity, 10), dp(activity, 8), dp(activity, 10));
        row.setFocusable(true);
        row.setOnClickListener(v -> action.run());
        row.setContentDescription(title + "，" + detail);
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(android.widget.Button.class.getName());
            }
        });
        TypedArray attrs = activity.obtainStyledAttributes(new int[]{android.R.attr.selectableItemBackground});
        row.setBackgroundResource(attrs.getResourceId(0, 0));
        attrs.recycle();
        ImageView icon = icon(iconId, R.attr.colorOnSecondaryContainer);
        GradientDrawable role = new GradientDrawable();
        role.setColor(color(activity, R.attr.colorSecondaryContainer));
        role.setCornerRadius(dp(activity, 14));
        icon.setBackground(role);
        int iconPad = dp(activity, 9);
        icon.setPadding(iconPad, iconPad, iconPad, iconPad);
        row.addView(icon, new LinearLayout.LayoutParams(dp(activity, 42), dp(activity, 42)));
        LinearLayout labels = new LinearLayout(activity);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMarginStart(dp(activity, 14));
        params.setMarginEnd(dp(activity, 10));
        row.addView(labels, params);
        var name = label(labels, title, 16, true);
        var supporting = label(labels, detail, 13, false);
        muted(supporting);
        ((LinearLayout.LayoutParams)name.getLayoutParams()).bottomMargin = dp(activity, 2);
        ((LinearLayout.LayoutParams)supporting.getLayoutParams()).bottomMargin = 0;
        ImageView chevron = icon(io.github.miam1ku.mibandoplusbridge.R.drawable.ic_bridge_chevron,
                R.attr.colorOnSurfaceVariant);
        chevron.setScaleX(activity.getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? -1 : 1);
        row.addView(chevron, new LinearLayout.LayoutParams(dp(activity, 20), dp(activity, 20)));
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private ImageView icon(int drawable, int colorAttr) {
        ImageView image = new ImageView(activity);
        image.setImageResource(drawable);
        image.setImageTintList(ColorStateList.valueOf(color(activity, colorAttr)));
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return image;
    }

    public void setLastChildMargin(LinearLayout parent, int space) {
        int count = parent.getChildCount();
        if (count == 0) return;
        View last = parent.getChildAt(count - 1);
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) last.getLayoutParams();
        params.bottomMargin = dp(activity, space);
        last.setLayoutParams(params);
    }

    private LinearLayout cardWith(LinearLayout parent, int fill) {
        MaterialCardView card = new MaterialCardView(activity);
        card.setCardElevation(0);
        card.setRadius(dp(activity, 24));
        card.setStrokeWidth(0);
        card.setCardBackgroundColor(fill);
        LinearLayout inner = new LinearLayout(activity);
        inner.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 16);
        inner.setPadding(pad, pad, pad, dp(activity, 10));
        card.addView(inner, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(activity, 12);
        parent.addView(card, params);
        return inner;
    }

    private MaterialButton material(LinearLayout parent, String title, int styleAttr, Runnable action) {
        MaterialButton button = new MaterialButton(activity, null, styleAttr);
        button.setText(title);
        button.setAllCaps(false);
        button.setMinHeight(dp(activity, 48));
        button.setInsetTop(dp(activity, 4));
        button.setInsetBottom(dp(activity, 4));
        button.setCornerRadius(dp(activity, 24));
        button.setOnClickListener(view -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(activity, 8);
        parent.addView(button, params);
        return button;
    }

    private TextView label(LinearLayout parent, String value, int sp, boolean heading) {
        TextView text = new TextView(activity);
        text.setText(value);
        text.setTextSize(sp);
        text.setLineSpacing(0, heading ? 1.08f : 1.18f);
        text.setTextColor(color(activity, R.attr.colorOnSurface));
        if (heading) text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(activity, heading ? 8 : 10);
        parent.addView(text, params);
        return text;
    }

    private int background(Tone tone) {
        return switch (tone) {
            case POSITIVE -> color(activity, R.attr.colorPrimaryContainer);
            case ACTIVE -> color(activity, R.attr.colorTertiaryContainer);
            case NEUTRAL -> color(activity, R.attr.colorSurfaceVariant);
            case ATTENTION -> color(activity, R.attr.colorErrorContainer);
        };
    }

    private int onBackground(Tone tone) {
        return switch (tone) {
            case POSITIVE -> color(activity, R.attr.colorOnPrimaryContainer);
            case ACTIVE -> color(activity, R.attr.colorOnTertiaryContainer);
            case NEUTRAL -> color(activity, R.attr.colorOnSurfaceVariant);
            case ATTENTION -> color(activity, R.attr.colorOnErrorContainer);
        };
    }

    private int foreground(Tone tone) {
        return switch (tone) {
            case POSITIVE -> color(activity, ATTR_COLOR_PRIMARY);
            case ACTIVE -> color(activity, R.attr.colorTertiary);
            case NEUTRAL -> color(activity, R.attr.colorOnSurfaceVariant);
            case ATTENTION -> color(activity, ATTR_COLOR_ERROR);
        };
    }

    private static int color(android.content.Context context, int attr) {
        return MaterialColors.getColor(context, attr, 0);
    }

    public static int dp(android.content.Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}

package com.parmesh.livetv;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** A TV-sized dialog with explicit initial focus and focus restoration on dismissal. */
final class TvDialog {
    private final MainActivity activity;
    private final Dialog dialog;
    private final LinearLayout card;
    private final LinearLayout body;
    private final View opener;
    private Runnable onDismiss;
    private Runnable selection;

    TvDialog(MainActivity activity, String title) {
        this.activity = activity;
        opener = activity.dialogOpener();
        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        card = activity.vertical();
        card.setPadding(activity.dp(24), activity.dp(20), activity.dp(24), activity.dp(20));
        card.setBackground(activity.box(MainActivity.PANEL, MainActivity.EDGE, 16));
        TextView heading = activity.text(title, 25, MainActivity.TEXT);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setMaxLines(2);
        card.addView(heading);
        body = activity.vertical();
        ScrollView scroller = new ScrollView(activity);
        scroller.setFocusable(false);
        scroller.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        scroller.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        scroller.addView(body, new ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        card.addView(scroller, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1));
        dialog.setTitle(title);
        dialog.setContentView(card);
        dialog.setOnDismissListener(unused -> {
            if (activity.dialogs.remove(this)
                    && opener != null
                    && opener.isShown()
                    && opener.isEnabled()) opener.requestFocusFromTouch();
            if (onDismiss != null) onDismiss.run();
            if (selection != null) selection.run();
        });
    }

    void add(View view, int top) {
        LinearLayout.LayoutParams size =
                new LinearLayout.LayoutParams(
                        MATCH_PARENT, view instanceof Button ? activity.dp(44) : WRAP_CONTENT);
        size.topMargin = activity.dp(top);
        body.addView(view, size);
    }

    Button action(int label, Runnable action) {
        return action(activity.getString(label), action);
    }

    Button action(String label, Runnable action) {
        return activity.button(
                label,
                () -> {
                    selection = action;
                    dialog.dismiss();
                });
    }

    void onCancel(Runnable action) {
        dialog.setOnCancelListener(unused -> action.run());
    }

    void onDismiss(Runnable action) {
        onDismiss = action;
    }

    void dismiss() {
        selection = null;
        dialog.dismiss();
    }

    boolean isShowing() {
        return dialog.isShowing();
    }

    Window window() {
        return dialog.getWindow();
    }

    ScrollView scroll(View content, int height) {
        ScrollView scroll = new ScrollView(activity);
        scroll.setScrollBarStyle(View.SCROLLBARS_INSIDE_INSET);
        scroll.setFocusable(false);
        scroll.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        scroll.setBackground(activity.focusBackground(MainActivity.BG));
        scroll.setPadding(activity.dp(12), activity.dp(8), activity.dp(12), activity.dp(8));
        scroll.addView(content);
        LinearLayout.LayoutParams size =
                new LinearLayout.LayoutParams(MATCH_PARENT, activity.dp(height));
        size.topMargin = activity.dp(12);
        body.addView(scroll, size);
        return scroll;
    }

    void show(View focus) {
        Window window = window();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(.65f);
        window.setGravity(Gravity.CENTER);
        dialog.show();
        activity.dialogs.add(this);
        View decor = activity.getWindow().getDecorView();
        int width = decor.getWidth();
        int height = decor.getHeight();
        int dialogWidth =
                Math.min(activity.dp(580), Math.max(activity.dp(240), width - activity.dp(32)));
        window.setLayout(dialogWidth, WRAP_CONTENT);
        if (height > 0) {
            Runnable clamp =
                    () -> {
                        int decorHeight = decor.getHeight();
                        if (dialog.isShowing() && decorHeight > 0) {
                            int maxHeight =
                                    Math.max(activity.dp(240), decorHeight - activity.dp(48));
                            if (card.getHeight() > maxHeight)
                                window.setLayout(dialogWidth, maxHeight);
                        }
                    };
            card.post(clamp);
            card.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                int decorHeight = decor.getHeight();
                if (decorHeight > 0
                        && b - t > Math.max(activity.dp(240), decorHeight - activity.dp(48)))
                    card.post(clamp);
            });
        }
        if (focus != null) {
            focus.requestFocusFromTouch();
            card.post(() -> {
                if (dialog.isShowing() && !card.hasFocus()) focus.requestFocusFromTouch();
            });
        }
    }
}

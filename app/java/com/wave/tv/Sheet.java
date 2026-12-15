package com.wave.tv;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/**
 * Every pop-up in the app, drawn in the app's own hand.
 *
 * These used to be stock AlertDialogs: a grey box with teal buttons on
 * Google TV and another grey box on Fire TV, neither of them anything like
 * the screen they opened over. This is one panel instead — the surface
 * colour under an accent rule, monospace type, and buttons that use the same
 * focus treatment as everything else, so the one thing the remote is on is
 * always the one thing lit.
 *
 * Built like a sentence: kicker, title, body, then a row of buttons or a
 * column of items. Nothing here holds a reference to the activity's state;
 * callers pass what to run.
 */
final class Sheet {

    static final int PLAIN = 0, PRIMARY = 1, DANGER = 2, CURRENT = 3;

    private final Activity a;
    private final Palette p;
    private final Dialog d;
    private final LinearLayout body;
    private LinearLayout row, list;
    private View focusFirst;
    private Button lastButton;
    private TextView lastText;
    private Runnable onDismiss;
    private final java.util.Map<View, Runnable> focusHooks = new java.util.HashMap<>();
    private int widthDp = 560;

    Sheet(Activity a, Palette p) {
        this.a = a;
        this.p = p;
        d = new Dialog(a, android.R.style.Theme_Material_Dialog_NoActionBar);

        LinearLayout frame = new LinearLayout(a);
        frame.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(p.surface);
        float r = dp(6);
        bg.setCornerRadii(new float[]{0, 0, 0, 0, r, r, r, r});
        frame.setBackground(bg);

        View rule = new View(a);
        rule.setBackgroundColor(p.accent);
        frame.addView(rule, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));

        body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(32), dp(26), dp(32), dp(24));
        frame.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        d.setContentView(frame);
        d.setOnDismissListener(x -> {
            if (onDismiss != null) onDismiss.run();
        });
    }

    /* ---- content --------------------------------------------------------- */

    /** The small accent caption above the title. */
    Sheet kicker(String s) {
        TextView t = text(s, 11, p.accentText, false);
        t.setLetterSpacing(0.2f);
        add(t, 0);
        return this;
    }

    Sheet title(String s) {
        TextView t = prose(s, 24, p.ink, true);
        t.setLineSpacing(0, 1.1f);
        add(t, 8);
        return this;
    }

    /** A paragraph in the quiet colour. Long text scrolls rather than pushing the buttons off. */
    Sheet text(String s) {
        TextView t = prose(s, 14, p.muted, false);
        t.setLineSpacing(dp(3), 1f);
        lastText = t;
        if (s.length() > 500) {
            ScrollView sv = new ScrollView(a);
            sv.addView(t);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(220));
            lp.topMargin = dp(12);
            body.addView(sv, lp);
        } else {
            add(t, 12);
        }
        return this;
    }

    /** A small section caption, muted, for a list that follows. */
    Sheet caption(String s) {
        View rule = new View(a);
        rule.setBackgroundColor(Colors.withAlpha(p.ink, 40));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        rlp.topMargin = dp(16);
        body.addView(rule, rlp);
        TextView t = text(s, 11, p.muted, false);
        t.setLetterSpacing(0.2f);
        add(t, 14);
        return this;
    }

    Sheet bullets(List<String> items) {
        for (String s : items) {
            TextView t = prose("•  " + s, 15, p.ink, false);
            t.setLineSpacing(dp(2), 1f);
            add(t, 8);
        }
        return this;
    }

    Sheet view(View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        body.addView(v, lp);
        return this;
    }

    /** The remote legend at the foot, over a hairline. */
    Sheet hint(String s) {
        View rule = new View(a);
        rule.setBackgroundColor(Colors.withAlpha(p.ink, 40));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        rlp.topMargin = dp(18);
        body.addView(rule, rlp);
        TextView t = text(s, 11, p.muted, false);
        t.setLetterSpacing(0.1f);
        add(t, 12);
        return this;
    }

    /* ---- buttons --------------------------------------------------------- */

    /** A button in a row along the bottom; pressing it closes the sheet, then runs. */
    Sheet button(String label, int style, Runnable run) {
        return addToRow(label, style, run, true);
    }

    /** As button(), but the sheet stays open — the caller decides when it closes. */
    Sheet stay(String label, int style, Runnable run) {
        return addToRow(label, style, run, false);
    }

    /** Start a fresh row of buttons beneath whatever came before. */
    Sheet newRow() {
        row = null;
        return this;
    }

    /** A full-width choice in a column, as in a menu. Closes, then runs. */
    Sheet item(String label, int style, Runnable run) {
        if (list == null) {
            list = new LinearLayout(a);
            list.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(10);
            body.addView(list, lp);
        }
        Button b = button(label, style, run, true);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        lp.topMargin = dp(8);
        list.addView(b, lp);
        return this;
    }

    /** The last button added gets the remote first. Without this, the first button does. */
    Sheet focus() {
        focusFirst = lastButton;
        return this;
    }

    /** Some other view — a text field — gets the remote first. */
    Sheet focusOn(View v) {
        focusFirst = v;
        return this;
    }

    /** Run something whenever the last button added gains the remote. */
    Sheet onFocus(Runnable r) {
        if (lastButton != null) focusHooks.put(lastButton, r);
        return this;
    }

    /** The paragraph text() last added, so a caller can rewrite it (download progress). */
    TextView lastText() {
        return lastText;
    }

    Sheet width(int dp) {
        widthDp = dp;
        return this;
    }

    Sheet cancelable(boolean c) {
        d.setCancelable(c);
        return this;
    }

    Sheet onDismiss(Runnable r) {
        onDismiss = r;
        return this;
    }

    Dialog dialog() {
        return d;
    }

    boolean isShowing() {
        return d.isShowing();
    }

    void dismiss() {
        if (d.isShowing()) d.dismiss();
    }

    Sheet show() {
        if (a.isFinishing() || a.isDestroyed()) return this;
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(dp(widthDp), ViewGroup.LayoutParams.WRAP_CONTENT);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.72f);
        }
        d.show();
        if (focusFirst != null) {
            focusFirst.requestFocus();
            // A focus hook on the first button has to run for the initial
            // focus too, which can land before the listener sees a change.
            Runnable hook = focusHooks.get(focusFirst);
            if (hook != null) hook.run();
        }
        return this;
    }

    /* ---- internals ------------------------------------------------------- */

    private Sheet addToRow(String label, int style, Runnable run, boolean close) {
        if (row == null) {
            row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(22);
            body.addView(row, lp);
        }
        Button b = button(label, style, run, close);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(46));
        if (row.getChildCount() > 0) lp.leftMargin = dp(10);
        row.addView(b, lp);
        return this;
    }

    private Button button(String label, final int style, final Runnable run, final boolean close) {
        final Button b = new Button(a);
        b.setText(label);
        b.setAllCaps(true);
        b.setTextSize(13);
        b.setTypeface(Typeface.create(Typeface.MONOSPACE,
                style == CURRENT ? Typeface.BOLD : Typeface.NORMAL));
        b.setLetterSpacing(0.1f);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(20), 0, dp(20), 0);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        // After setSingleLine, which installs a transformation of its own and
        // would quietly undo the capitals.
        b.setAllCaps(true);
        b.setStateListAnimator(null);
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(4));
        b.setBackground(bg);
        styleButton(a, p, b, bg, style, false);
        b.setOnFocusChangeListener((v, has) -> {
            styleButton(a, p, b, bg, style, has);
            Runnable hook = focusHooks.get(b);
            if (has && hook != null) hook.run();
        });
        // The action runs first and the sheet closes after it, so whatever the
        // action decides — including that the sheet's own ending should not
        // count as a cancel — is settled before onDismiss hears about it.
        b.setOnClickListener(v -> {
            if (run != null) run.run();
            if (close) dismiss();
        });
        if (lastButton == null && focusFirst == null) focusFirst = b;
        lastButton = b;
        return b;
    }

    /**
     * One focus treatment for the whole app: the thing under the remote is
     * filled with the ink and ringed in the accent. Nothing else is — the
     * choice already in force is a quieter fill, and a destructive one only
     * changes its lettering.
     */
    static void styleButton(Activity a, Palette p, Button b, GradientDrawable bg,
                            int style, boolean focused) {
        if (focused) {
            focusLook(a, b, bg, p.surface, p);
            return;
        }
        bg.setStroke(0, Color.TRANSPARENT);
        if (style == CURRENT) {
            bg.setColor(Colors.blend(p.surface, p.ink, 0.2f));
            b.setTextColor(p.ink);
        } else {
            bg.setColor(Colors.blend(p.surface, p.ink, 0.08f));
            b.setTextColor(style == DANGER ? p.accentText : p.ink);
        }
    }

    /**
     * The one look for "this is under the remote", shared by every button in
     * the app: a warm tint of the surface it sits on, ringed in the accent —
     * the same as a focused station row. A solid fill in the text colour was
     * tried first; in the light theme that turned the focused button into a
     * black slab that looked like a different kind of control altogether.
     */
    static void focusLook(Activity a, Button b, GradientDrawable bg, int under, Palette p) {
        float density = a.getResources().getDisplayMetrics().density;
        bg.setColor(Colors.blend(under, p.accent, 0.22f));
        bg.setStroke(Math.round(3 * density), p.accent);
        b.setTextColor(p.ink);
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create(Typeface.MONOSPACE, bold ? Typeface.BOLD : Typeface.NORMAL));
        return t;
    }

    /**
     * The same, for a sheet's words rather than its chrome: the title, the
     * paragraph under it and the bullets. The kicker, the footnote and the
     * key hints keep monospace, where the letterspacing is the point.
     */
    private TextView prose(String s, float sp, int color, boolean bold) {
        TextView t = text(s, sp, color, bold);
        if (bold) Type.proseBold(t); else Type.prose(t);
        return t;
    }

    private void add(View v, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topDp);
        body.addView(v, lp);
    }

    private int dp(float v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }
}

package com.wave.tv;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * The marks on the home screen's buttons — the theme's sun / moon / broadcast,
 * the sleep timer's clock, the schedule's calendar, the settings gear and
 * add-a-station's plus — drawn
 * flat and tinted with the button's text. They were system emoji once, which
 * arrive full-colour in someone else's drawing style and were the only such
 * objects on a screen of monochrome type. The button under the remote spells
 * out its name beside its mark.
 */
class ThemeGlyph extends Drawable {
    static final int SUN = 0, MOON = 1, STATION = 2, CLOCK = 3, GEAR = 4, PLUS = 5, CALENDAR = 6;
    private final Paint p =
            new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int size;
    private int kind;

    ThemeGlyph(int sizePx) {
        size = sizePx;
        p.setStrokeCap(Paint.Cap.ROUND);
    }

    ThemeGlyph(int sizePx, int k) {
        this(sizePx);
        kind = k;
    }

    void set(int k) { kind = k; invalidateSelf(); }
    void tint(int c) { p.setColor(c); invalidateSelf(); }

    @Override public int getIntrinsicWidth() { return size; }
    @Override public int getIntrinsicHeight() { return size; }
    @Override public void setAlpha(int a) { p.setAlpha(a); }
    @Override public void setColorFilter(ColorFilter f) { p.setColorFilter(f); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        float cx = b.exactCenterX(), cy = b.exactCenterY();
        float u = Math.min(b.width(), b.height()) / 2f;
        if (kind == SUN) {
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(cx, cy, u * 0.42f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, u * 0.15f));
            for (int i = 0; i < 8; i++) {
                double a = Math.PI * i / 4.0;
                float sx = (float) (cx + Math.cos(a) * u * 0.66f);
                float sy = (float) (cy + Math.sin(a) * u * 0.66f);
                float ex = (float) (cx + Math.cos(a) * u * 0.95f);
                float ey = (float) (cy + Math.sin(a) * u * 0.95f);
                c.drawLine(sx, sy, ex, ey, p);
            }
        } else if (kind == MOON) {
            // Crescent as the difference of two discs, so it stays a solid
            // shape at any tint rather than needing a matching backdrop.
            Path full = new Path();
            full.addCircle(cx, cy, u * 0.82f, Path.Direction.CW);
            Path bite = new Path();
            bite.addCircle(cx + u * 0.42f, cy - u * 0.24f, u * 0.72f,
                    Path.Direction.CW);
            full.op(bite, Path.Op.DIFFERENCE);
            p.setStyle(Paint.Style.FILL);
            c.drawPath(full, p);
        } else if (kind == CALENDAR) {
            // Shows & schedule: a page of a calendar, two rings and a rule.
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, u * 0.15f));
            RectF page = new RectF(cx - u * 0.8f, cy - u * 0.62f, cx + u * 0.8f, cy + u * 0.82f);
            c.drawRoundRect(page, u * 0.14f, u * 0.14f, p);
            c.drawLine(cx - u * 0.8f, cy - u * 0.18f, cx + u * 0.8f, cy - u * 0.18f, p);
            c.drawLine(cx - u * 0.38f, cy - u * 0.95f, cx - u * 0.38f, cy - u * 0.45f, p);
            c.drawLine(cx + u * 0.38f, cy - u * 0.95f, cx + u * 0.38f, cy - u * 0.45f, p);
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(cx - u * 0.35f, cy + u * 0.3f, u * 0.12f, p);
            c.drawCircle(cx + u * 0.05f, cy + u * 0.3f, u * 0.12f, p);
        } else if (kind == PLUS) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, u * 0.17f));
            c.drawLine(cx - u * 0.75f, cy, cx + u * 0.75f, cy, p);
            c.drawLine(cx, cy - u * 0.75f, cx, cy + u * 0.75f, p);
        } else if (kind == CLOCK) {
            // The sleep timer: a clock face. Not a moon, which is the dark
            // theme's mark one button over.
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, u * 0.15f));
            c.drawCircle(cx, cy, u * 0.8f, p);
            c.drawLine(cx, cy, cx, cy - u * 0.48f, p);
            c.drawLine(cx, cy, cx + u * 0.36f, cy + u * 0.12f, p);
        } else if (kind == GEAR) {
            // Settings: a ring with eight square teeth.
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(u * 0.26f);
            c.drawCircle(cx, cy, u * 0.5f, p);
            p.setStrokeCap(Paint.Cap.BUTT);
            p.setStrokeWidth(u * 0.28f);
            for (int i = 0; i < 8; i++) {
                double a = Math.PI * i / 4.0;
                c.drawLine((float) (cx + Math.cos(a) * u * 0.55f), (float) (cy + Math.sin(a) * u * 0.55f),
                        (float) (cx + Math.cos(a) * u * 0.95f), (float) (cy + Math.sin(a) * u * 0.95f), p);
            }
            p.setStrokeCap(Paint.Cap.ROUND);
        } else {
            // Broadcast: a mast dot with two waves off it.
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(cx, cy, u * 0.2f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, u * 0.15f));
            for (int i = 1; i <= 2; i++) {
                float rr = u * (0.2f + 0.34f * i);
                RectF oval =
                        new RectF(cx - rr, cy - rr, cx + rr, cy + rr);
                c.drawArc(oval, -125, 70, false, p);
                c.drawArc(oval, 55, 70, false, p);
            }
        }
    }
}

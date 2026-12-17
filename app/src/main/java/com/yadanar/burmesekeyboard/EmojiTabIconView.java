package com.yadanar.burmesekeyboard;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;

/**
 * Monochrome outline icon for one emoji-category tab on the black keyboard.
 * Geometry is stored in dp and scaled at draw time; {@link #onDraw} allocates nothing.
 */
final class EmojiTabIconView extends View {
    enum Kind {
        RECENTS, SMILEYS, PEOPLE, NATURE, FOOD, TRAVEL, ACTIVITIES, OBJECTS, SYMBOLS, FLAGS
    }

    private static final int INACTIVE = 0xFF8A8A8A;
    private static final int INDICATOR = 0xFF6B8CFF;
    private static final float STROKE_DP = 1.55f;

    private final boolean selected;
    private final float density;

    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path strokePath = new Path();
    private final Path fillPath = new Path();
    private final RectF bounds = new RectF();

    EmojiTabIconView(Context context, Kind kind, boolean selected) {
        super(context);
        this.selected = selected;
        density = context.getResources().getDisplayMetrics().density;

        int color = selected ? Ui.INK : INACTIVE;
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setStrokeWidth(STROKE_DP);
        strokePaint.setColor(color);

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(color);

        barPaint.setStyle(Paint.Style.FILL);
        barPaint.setColor(INDICATOR);

        build(kind);

        setClickable(true);
        setFocusable(true);
        setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x2AFFFFFF),
                new ColorDrawable(0x00000000),
                new ColorDrawable(0xFFFFFFFF)));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float width = getWidth();
        float height = getHeight();
        int checkpoint = canvas.save();
        canvas.translate(width * 0.5f, height * 0.5f);
        canvas.scale(density, density);
        canvas.drawPath(strokePath, strokePaint);
        if (!fillPath.isEmpty()) {
            canvas.drawPath(fillPath, fillPaint);
        }
        canvas.restoreToCount(checkpoint);
        if (selected) {
            float inset = 2f * density;
            float bar = 2.5f * density;
            canvas.drawRect(inset, height - bar, width - inset, height, barPaint);
        }
    }

    private void build(Kind kind) {
        switch (kind) {
            case RECENTS:
                buildRecents();
                break;
            case SMILEYS:
                buildSmileys();
                break;
            case PEOPLE:
                buildPeople();
                break;
            case NATURE:
                buildNature();
                break;
            case FOOD:
                buildFood();
                break;
            case TRAVEL:
                buildTravel();
                break;
            case ACTIVITIES:
                buildActivities();
                break;
            case OBJECTS:
                buildObjects();
                break;
            case SYMBOLS:
                buildSymbols();
                break;
            case FLAGS:
                buildFlags();
                break;
            default:
                break;
        }
    }

    private void buildRecents() {
        strokePath.addCircle(0f, 0f, 7.45f, Path.Direction.CW);
        ray(-150f, 3.45f);
        ray(-30f, 5.15f);
    }

    private void buildSmileys() {
        strokePath.addCircle(0f, -0.15f, 7.45f, Path.Direction.CW);
        dot(-2.5f, -2.0f, 0.78f);
        dot(2.5f, -2.0f, 0.78f);
        arc(-3.85f, -0.45f, 3.85f, 5.25f, 16f, 148f);
    }

    private void buildPeople() {
        strokePath.addCircle(0f, -4.55f, 2.65f, Path.Direction.CW);
        arc(-7.4f, -0.2f, 7.4f, 14.6f, 180f, 180f);
    }

    private void buildNature() {
        strokePath.addCircle(-4.5f, -5.95f, 1.8f, Path.Direction.CW);
        strokePath.addCircle(4.5f, -5.95f, 1.8f, Path.Direction.CW);
        strokePath.addCircle(0f, 0.9f, 6.85f, Path.Direction.CW);
        strokePath.addCircle(0f, 3.2f, 1.55f, Path.Direction.CW);
        dot(-2.35f, 0.1f, 0.64f);
        dot(2.35f, 0.1f, 0.64f);
        dot(0f, 3.0f, 0.44f);
    }

    private void buildFood() {
        bounds.set(-7.2f, -5.35f, 7.2f, 7.25f);
        strokePath.addOval(bounds, Path.Direction.CW);
        strokePath.moveTo(-1.45f, -4.7f);
        strokePath.quadTo(0.15f, -3.65f, 1.55f, -4.85f);
        strokePath.moveTo(0.3f, -5.1f);
        strokePath.lineTo(0.9f, -7.45f);
        strokePath.moveTo(0.75f, -6.85f);
        strokePath.cubicTo(2.65f, -7.65f, 5.2f, -6.7f, 4.3f, -5.25f);
        strokePath.cubicTo(3.2f, -4.7f, 1.65f, -5.3f, 0.75f, -6.85f);
        strokePath.close();
    }

    private void buildTravel() {
        strokePath.moveTo(-3.9f, -1.95f);
        strokePath.lineTo(-2.45f, -6.15f);
        strokePath.lineTo(2.45f, -6.15f);
        strokePath.lineTo(3.9f, -1.95f);
        roundRect(-7.4f, -1.95f, 7.4f, 3.4f, 1.25f);
        roundRect(-6.25f, 2.9f, -3.3f, 6.15f, 1.0f);
        roundRect(3.3f, 2.9f, 6.25f, 6.15f, 1.0f);
        dot(-3.6f, 0.6f, 0.85f);
        dot(3.6f, 0.6f, 0.85f);
    }

    private void buildActivities() {
        strokePath.addCircle(0f, 0f, 7.45f, Path.Direction.CW);
        float radius = 2.85f;
        float x0 = 0f;
        float y0 = -radius;
        float x1 = 0.951057f * radius;
        float y1 = -0.309017f * radius;
        float x2 = 0.587785f * radius;
        float y2 = 0.809017f * radius;
        float x3 = -x2;
        float y3 = y2;
        float x4 = -x1;
        float y4 = y1;
        strokePath.moveTo(x0, y0);
        strokePath.lineTo(x1, y1);
        strokePath.lineTo(x2, y2);
        strokePath.lineTo(x3, y3);
        strokePath.lineTo(x4, y4);
        strokePath.close();
        seam(x0, y0);
        seam(x1, y1);
        seam(x2, y2);
        seam(x3, y3);
        seam(x4, y4);
    }

    private void buildObjects() {
        strokePath.addCircle(0f, -6.52f, 0.85f, Path.Direction.CW);
        bounds.set(-5.15f, -5.75f, 5.15f, 4.55f);
        strokePath.moveTo(-5.15f, -0.6f);
        strokePath.arcTo(bounds, 180f, 180f);
        strokePath.lineTo(7.35f, 4.5f);
        strokePath.lineTo(-7.35f, 4.5f);
        strokePath.close();
        dot(0f, 6.7f, 1.2f);
    }

    private void buildSymbols() {
        strokePath.moveTo(0f, 7.12f);
        strokePath.lineTo(-1.12f, 6.09f);
        strokePath.cubicTo(-5.13f, 2.46f, -7.78f, 0.06f, -7.78f, -2.87f);
        strokePath.cubicTo(-7.78f, -5.27f, -5.90f, -7.15f, -3.50f, -7.15f);
        strokePath.cubicTo(-2.15f, -7.15f, -0.85f, -6.52f, 0f, -5.53f);
        strokePath.cubicTo(0.85f, -6.52f, 2.15f, -7.15f, 3.50f, -7.15f);
        strokePath.cubicTo(5.90f, -7.15f, 7.78f, -5.27f, 7.78f, -2.87f);
        strokePath.cubicTo(7.78f, 0.06f, 5.13f, 2.46f, 1.12f, 6.09f);
        strokePath.close();
    }

    private void buildFlags() {
        strokePath.moveTo(-6.85f, -7.55f);
        strokePath.lineTo(-6.85f, 7.65f);
        strokePath.moveTo(-6.85f, -5.95f);
        strokePath.quadTo(0.2f, -7.45f, 7.15f, -5.35f);
        strokePath.lineTo(7.15f, 0.15f);
        strokePath.quadTo(0.2f, -1.85f, -6.85f, 0.95f);
    }

    private void ray(float degrees, float length) {
        double radians = Math.toRadians(degrees);
        strokePath.moveTo(0f, 0f);
        strokePath.lineTo((float) (Math.cos(radians) * length), (float) (Math.sin(radians) * length));
    }

    private void seam(float x, float y) {
        float len = (float) Math.hypot(x, y);
        strokePath.moveTo(x, y);
        strokePath.lineTo(x / len * 7.45f, y / len * 7.45f);
    }

    private void dot(float cx, float cy, float radius) {
        fillPath.addCircle(cx, cy, radius, Path.Direction.CW);
    }

    private void arc(float left, float top, float right, float bottom, float start, float sweep) {
        bounds.set(left, top, right, bottom);
        strokePath.addArc(bounds, start, sweep);
    }

    private void roundRect(float left, float top, float right, float bottom, float radius) {
        bounds.set(left, top, right, bottom);
        strokePath.addRoundRect(bounds, radius, radius, Path.Direction.CW);
    }
}

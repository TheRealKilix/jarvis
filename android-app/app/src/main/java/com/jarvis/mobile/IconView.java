package com.jarvis.mobile;

import android.content.Context;
import android.util.AttributeSet;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

final class IconView extends View {
    private final String icon;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    IconView(Context context) {
        this(context, "plus", android.graphics.Color.WHITE);
    }

    IconView(Context context, AttributeSet attributes) {
        this(context, "plus", android.graphics.Color.WHITE);
    }

    IconView(Context context, String icon, int color) {
        super(context);
        this.icon = icon;
        paint.setColor(color);
        paint.setStrokeWidth(1.8f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStyle(Paint.Style.STROKE);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float scale = Math.min(getWidth(), getHeight()) / 24f;
        canvas.save();
        canvas.translate((getWidth() - 24 * scale) / 2f, (getHeight() - 24 * scale) / 2f);
        canvas.scale(scale, scale);
        switch (icon) {
            case "menu" -> drawMenu(canvas);
            case "plus" -> drawPlus(canvas);
            case "send" -> drawSend(canvas);
            case "more" -> drawMore(canvas);
            case "close" -> drawClose(canvas);
            case "edit" -> drawEdit(canvas);
            case "settings" -> drawSettings(canvas);
            case "copy" -> drawCopy(canvas);
            case "mic" -> drawMic(canvas);
            case "image" -> drawImage(canvas);
            default -> drawPlus(canvas);
        }
        canvas.restore();
    }

    private void drawMenu(Canvas canvas) {
        canvas.drawLine(4, 6, 20, 6, paint);
        canvas.drawLine(4, 12, 16, 12, paint);
        canvas.drawLine(4, 18, 20, 18, paint);
    }

    private void drawPlus(Canvas canvas) {
        canvas.drawLine(12, 5, 12, 19, paint);
        canvas.drawLine(5, 12, 19, 12, paint);
    }

    private void drawSend(Canvas canvas) {
        Path path = new Path();
        path.moveTo(12, 19);
        path.lineTo(12, 5);
        path.moveTo(6, 11);
        path.lineTo(12, 5);
        path.lineTo(18, 11);
        canvas.drawPath(path, paint);
    }

    private void drawMore(Canvas canvas) {
        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(12, 5, 1.5f, paint);
        canvas.drawCircle(12, 12, 1.5f, paint);
        canvas.drawCircle(12, 19, 1.5f, paint);
    }

    private void drawClose(Canvas canvas) {
        canvas.drawLine(6, 6, 18, 18, paint);
        canvas.drawLine(18, 6, 6, 18, paint);
    }

    private void drawEdit(Canvas canvas) {
        Path pencil = new Path();
        pencil.moveTo(5, 17);
        pencil.lineTo(15, 7);
        pencil.lineTo(18, 10);
        pencil.lineTo(8, 20);
        pencil.lineTo(4, 21);
        pencil.close();
        canvas.drawPath(pencil, paint);
        canvas.drawLine(13, 9, 16, 12, paint);
    }

    private void drawSettings(Canvas canvas) {
        for (int index = 0; index < 8; index++) {
            double angle = Math.PI * index / 4;
            float startX = (float) (12 + Math.cos(angle) * 7);
            float startY = (float) (12 + Math.sin(angle) * 7);
            float endX = (float) (12 + Math.cos(angle) * 9.5);
            float endY = (float) (12 + Math.sin(angle) * 9.5);
            canvas.drawLine(startX, startY, endX, endY, paint);
        }
        canvas.drawCircle(12, 12, 6, paint);
        canvas.drawCircle(12, 12, 2, paint);
    }

    private void drawCopy(Canvas canvas) {
        canvas.drawRoundRect(8, 8, 20, 20, 2, 2, paint);
        Path path = new Path();
        path.moveTo(16, 8);
        path.lineTo(16, 5);
        path.quadTo(16, 4, 15, 4);
        path.lineTo(5, 4);
        path.quadTo(4, 4, 4, 5);
        path.lineTo(4, 15);
        path.quadTo(4, 16, 5, 16);
        path.lineTo(8, 16);
        canvas.drawPath(path, paint);
    }

    private void drawMic(Canvas canvas) {
        canvas.drawRoundRect(9, 3, 15, 14, 3, 3, paint);
        Path path = new Path();
        path.moveTo(6, 11);
        path.cubicTo(6, 19, 18, 19, 18, 11);
        path.moveTo(12, 18);
        path.lineTo(12, 21);
        path.moveTo(9, 21);
        path.lineTo(15, 21);
        canvas.drawPath(path, paint);
    }

    private void drawImage(Canvas canvas) {
        canvas.drawRoundRect(3, 4, 21, 20, 2, 2, paint);
        canvas.drawCircle(9, 9, 1.5f, paint);
        Path mountains = new Path();
        mountains.moveTo(5, 17);
        mountains.lineTo(10, 12);
        mountains.lineTo(13, 15);
        mountains.lineTo(16, 11);
        mountains.lineTo(20, 16);
        canvas.drawPath(mountains, paint);
    }
}

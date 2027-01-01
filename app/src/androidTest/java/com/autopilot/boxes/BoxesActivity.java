package com.autopilot.boxes;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * Sixteen boxes of different shapes and colors. Most carry the same symbol and open when tapped; the others must be left alone.
 * Everything is painted, so nothing but the picture tells where the boxes are. The score line is readable text, for the test only.
 * Java, because this runs in the test APK's own process, which does not include the Kotlin library.
 */
public class BoxesActivity extends Activity {
    private TextView score;
    private Board board;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout root = new FrameLayout(this);
        board = new Board(this);
        root.addView(board);
        score = new TextView(this);
        score.setGravity(Gravity.CENTER);
        score.setTextColor(Color.WHITE);
        score.setTextSize(16);
        score.setPadding(0, 160, 0, 0);
        root.addView(score, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        setContentView(root);
        board.deal(1);
    }

    /** Starting it again deals new boxes, in other places, shapes and colors. */
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.hasExtra("round")) board.deal(intent.getIntExtra("round", 1));
    }

    private class Board extends View {
        private static final int N = 4;
        /** Cells that must not be tapped, with the symbol they show instead. */
        private final String[] other = new String[N * N];
        private final boolean[] open = new boolean[N * N];
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int round = 1;
        private int opened;
        private int wrong;

        /** The label lets the test find where the board is; it says nothing about the boxes. */
        Board(Context c) { super(c); setContentDescription("Board"); }

        void deal(int round) {
            this.round = round;
            opened = 0;
            wrong = 0;
            for (int i = 0; i < N * N; i++) { open[i] = false; other[i] = null; }
            other[(round * 5) % 16] = "!";
            other[(round * 5 + 3) % 16] = "2";
            other[(round * 5 + 7) % 16] = "×";
            other[(round * 5 + 10) % 16] = "";
            report();
            invalidate();
        }

        private void report() { score.setText("Round " + round + ": opened " + opened + ", wrong " + wrong); }

        private float cell() { return getWidth() / (N + 0.4f); }
        private float left() { return getWidth() * 0.2f / (N + 0.4f); }
        private float top() { return getHeight() * 0.5f - cell() * N * 0.4f; }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() != MotionEvent.ACTION_DOWN) return true;
            int col = (int) Math.floor((e.getX() - left()) / cell());
            int row = (int) Math.floor((e.getY() - top()) / cell());
            if (col < 0 || col >= N || row < 0 || row >= N || open[row * N + col] || other[row * N + col] != null) wrong++;
            else { open[row * N + col] = true; opened++; }
            report();
            invalidate();
            return true;
        }

        @Override protected void onDraw(Canvas c) {
            paint.setShader(new LinearGradient(0, 0, 0, getHeight(), 0xFF23345E, 0xFF4C2A63, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, getWidth(), getHeight(), paint);
            paint.setShader(null);
            double t = SystemClock.uptimeMillis() / 1000.0;
            for (int i = 0; i < N * N; i++) {
                if (open[i]) continue;
                float cx = left() + (i % N + 0.5f) * cell();
                float cy = top() + (i / N + 0.5f) * cell();
                c.save();
                // Every box breathes and sways a little, out of step with the others.
                float s = 1 + 0.03f * (float) Math.sin(t * 2 + i);
                c.scale(s, s, cx, cy);
                c.rotate(2.5f * (float) Math.sin(t * 1.7 + i * 2), cx, cy);
                box(c, i, cx, cy, cell() * 0.42f);
                symbol(c, other[i] == null ? "·?" : other[i], cx, cy, cell() * 0.40f);
                c.restore();
            }
            postInvalidateDelayed(120);
        }

        private void box(Canvas c, int i, float cx, float cy, float r) {
            int kind = (i * 3 + round) % 8;
            int color = Color.HSVToColor(new float[] {(i * 47 + round * 90) % 360, 0.65f, 0.80f});
            int dark = Color.HSVToColor(new float[] {(i * 47 + round * 90) % 360, 0.75f, 0.50f});
            Path p = new Path();
            if (kind == 0) p.addCircle(cx, cy, r, Path.Direction.CW);
            else if (kind == 1) p.addRoundRect(cx - r, cy - r, cx + r, cy + r, r * 0.3f, r * 0.3f, Path.Direction.CW);
            else if (kind == 2) p.addRect(cx - r, cy - r * 0.85f, cx + r, cy + r * 0.85f, Path.Direction.CW);
            else if (kind == 3) p.addOval(cx - r, cy - r * 0.8f, cx + r, cy + r * 0.8f, Path.Direction.CW);
            else {
                int corners = new int[] {4, 5, 6, 8}[kind - 4];
                for (int k = 0; k < corners; k++) {
                    double a = Math.PI * 2 * k / corners - Math.PI / 2;
                    float x = cx + r * 1.1f * (float) Math.cos(a), y = cy + r * 1.1f * (float) Math.sin(a);
                    if (k == 0) p.moveTo(x, y); else p.lineTo(x, y);
                }
                p.close();
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new LinearGradient(0, cy - r, 0, cy + r, color, dark, Shader.TileMode.CLAMP));
            c.drawPath(p, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(r * 0.09f);
            paint.setColor(i % 2 == 0 ? 0xFFF5E6B8 : 0xFF1C1430);
            c.drawPath(p, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        private void symbol(Canvas c, String text, float cx, float cy, float size) {
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(size);
            float y = cy + size * 0.36f;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(size * 0.16f);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setColor(0xFF2A1B10);
            c.drawText(text, cx, y, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFFFFFFFF);
            c.drawText(text, cx, y, paint);
        }
    }
}

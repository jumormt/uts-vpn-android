package dev.utsvpn.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;
import java.util.function.IntConsumer;

public final class ZoomImageView extends ImageView {
    private final Matrix matrix = new Matrix();
    private final GestureDetector gestures;
    private final ScaleGestureDetector pinch;
    private float zoom = 1, x, y;
    private boolean multitouch;
    IntConsumer onSwipe;

    public ZoomImageView(Context context, AttributeSet attrs) {
        super(context, attrs);
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                scale(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onDoubleTap(MotionEvent event) {
                if (zoom > 1.01f) reset(); else scale(2.5f, event.getX(), event.getY());
                return true;
            }
            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                if (!pinch.isInProgress() && zoom > 1) {
                    x -= dx;
                    y -= dy;
                    apply();
                }
                return true;
            }
            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                if (a == null || multitouch || zoom > 1.01f || onSwipe == null) return false;
                if (Math.abs(vx) <= Math.abs(vy) || Math.abs(b.getX() - a.getX()) < getWidth() * .12f) return false;
                onSwipe.accept(vx < 0 ? 1 : -1);
                return true;
            }
            @Override public boolean onSingleTapConfirmed(MotionEvent event) { return performClick(); }
        });
    }

    // GestureDetector calls performClick only after ruling out a double-tap.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) multitouch = false;
        if (event.getPointerCount() > 1) multitouch = true;
        pinch.onTouchEvent(event);
        gestures.onTouchEvent(event);
        return true;
    }

    @Override public boolean performClick() { return super.performClick(); }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        reset();
    }

    @Override public void setImageBitmap(Bitmap bitmap) {
        super.setImageBitmap(bitmap);
        reset();
    }

    void reset() {
        zoom = 1;
        x = y = 0;
        apply();
    }

    private void scale(float factor, float fx, float fy) {
        float next = Math.min(6f, Math.max(1f, zoom * factor));
        x += (fx - getWidth() / 2f - x) * (1f - next / zoom);
        y += (fy - getHeight() / 2f - y) * (1f - next / zoom);
        zoom = next;
        apply();
    }

    private void apply() {
        if (getDrawable() == null || getWidth() == 0 || getHeight() == 0) return;
        float w = getDrawable().getIntrinsicWidth(), h = getDrawable().getIntrinsicHeight();
        if (w <= 0 || h <= 0) return;
        float scale = Math.min(getWidth() / w, getHeight() / h) * zoom;
        float left = (getWidth() - w * scale) / 2f, top = (getHeight() - h * scale) / 2f;
        x = left >= 0 ? 0 : Math.max(left, Math.min(-left, x));
        y = top >= 0 ? 0 : Math.max(top, Math.min(-top, y));
        matrix.setScale(scale, scale);
        matrix.postTranslate(left + x, top + y);
        setImageMatrix(matrix);
    }
}

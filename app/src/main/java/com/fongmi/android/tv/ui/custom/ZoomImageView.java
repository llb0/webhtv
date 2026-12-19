package com.fongmi.android.tv.ui.custom;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatImageView;

/**
 * 看图页用的可缩放图片视图：双指缩放、放大后单指拖动、双击放大/还原。
 *
 * <p>基线永远是「整图 FIT_CENTER」：{@link #baseScale} 由控件尺寸与图片尺寸算出，
 * 缩放范围固定在 baseScale ~ baseScale*{@link #MAX_ZOOM_FACTOR}，所以任何一次手势结束
 * 都不会缩出黑边、也不会比屏幕还小。
 *
 * <p>与 ViewPager2 的配合：未放大时不消费触摸（翻页手势照旧交给 pager）；
 * 一旦放大或出现第二根手指，就 requestDisallowInterceptTouchEvent 把触摸留在本控件里，
 * 拖动到边界也不还给 pager —— 否则放大状态下想平移会突然翻页。
 */
public class ZoomImageView extends AppCompatImageView {

    private static final float MAX_ZOOM_FACTOR = 4f;

    private final Matrix matrix = new Matrix();
    private final float[] values = new float[9];

    private ScaleGestureDetector scaleDetector;
    private GestureDetector tapDetector;

    private float baseScale = 1f;
    private float scale = 1f;
    private float lastX;
    private float lastY;
    private Runnable onTap;

    public ZoomImageView(@NonNull Context context) {
        this(context, null);
    }

    public ZoomImageView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setScaleType(ScaleType.MATRIX);
        scaleDetector = new ScaleGestureDetector(context, new ScaleListener());
        tapDetector = new GestureDetector(context, new TapListener());
    }

    public void setOnTap(Runnable onTap) {
        this.onTap = onTap;
    }

    @Override
    public void setImageBitmap(Bitmap bm) {
        super.setImageBitmap(bm);
        reset();
    }

    @Override
    public void setImageDrawable(@Nullable Drawable drawable) {
        super.setImageDrawable(drawable);
        reset();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        reset();
    }

    /** 回到「整图 FIT_CENTER」。翻页、换图、重新加载都调用它。 */
    public void reset() {
        Drawable drawable = getDrawable();
        if (drawable == null || getWidth() == 0 || getHeight() == 0) {
            baseScale = scale = 1f;
            return;
        }
        float iw = Math.max(drawable.getIntrinsicWidth(), 1);
        float ih = Math.max(drawable.getIntrinsicHeight(), 1);
        baseScale = Math.min(getWidth() / iw, getHeight() / ih);
        scale = baseScale;
        applyCentered(scale);
    }

    private void applyCentered(float target) {
        Drawable drawable = getDrawable();
        if (drawable == null) return;
        float iw = Math.max(drawable.getIntrinsicWidth(), 1);
        float ih = Math.max(drawable.getIntrinsicHeight(), 1);
        matrix.reset();
        matrix.setScale(target, target, 0, 0);
        matrix.postTranslate((getWidth() - iw * target) / 2f, (getHeight() - ih * target) / 2f);
        setImageMatrix(matrix);
    }

    private boolean isZoomed() {
        return scale > baseScale + 0.01f;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (getDrawable() == null) return super.onTouchEvent(event);
        scaleDetector.onTouchEvent(event);
        tapDetector.onTouchEvent(event);
        int action = event.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                lastX = event.getX();
                lastY = event.getY();
                if (isZoomed()) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                return false;
            case MotionEvent.ACTION_POINTER_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (isZoomed() || event.getPointerCount() > 1 || scaleDetector.isInProgress()) {
                    drag(event.getX() - lastX, event.getY() - lastY);
                    lastX = event.getX();
                    lastY = event.getY();
                    return true;
                }
                return false;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (isZoomed()) {
                    getParent().requestDisallowInterceptTouchEvent(false);
                    return true;
                }
                return false;
            default:
                return isZoomed();
        }
    }

    private void drag(float dx, float dy) {
        matrix.getValues(values);
        float scaleX = values[Matrix.MSCALE_X];
        float transX = values[Matrix.MTRANS_X] + dx;
        float transY = values[Matrix.MTRANS_Y] + dy;
        float iw = getDrawable() == null ? 0 : getDrawable().getIntrinsicWidth();
        float ih = getDrawable() == null ? 0 : getDrawable().getIntrinsicHeight();
        float contentW = iw * scaleX;
        float contentH = ih * scaleX;
        transX = clamp(transX, getWidth() - contentW, 0);
        transY = clamp(transY, getHeight() - contentH, 0);
        values[Matrix.MTRANS_X] = transX;
        values[Matrix.MTRANS_Y] = transY;
        matrix.setValues(values);
        setImageMatrix(matrix);
    }

    /** 内容比控件小时居中，比控件大时把边界卡在控件边上。 */
    private static float clamp(float value, float min, float max) {
        if (min > max) return (min + max) / 2f;
        return Math.max(min, Math.min(max, value));
    }

    private class ScaleListener extends ScaleGestureDetector.SimpleOnScaleGestureListener {

        @Override
        public boolean onScale(ScaleGestureDetector detector) {
            float factor = detector.getScaleFactor();
            float target = Math.max(baseScale, Math.min(baseScale * MAX_ZOOM_FACTOR, scale * factor));
            float applied = target / scale;
            if (Math.abs(applied - 1f) < 0.0001f) return true;
            matrix.postScale(applied, applied, detector.getFocusX(), detector.getFocusY());
            scale = target;
            setImageMatrix(matrix);
            drag(0, 0);
            return true;
        }
    }

    private class TapListener extends GestureDetector.SimpleOnGestureListener {

        @Override
        public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
            if (onTap != null) onTap.run();
            return true;
        }

        @Override
        public boolean onDoubleTap(@NonNull MotionEvent e) {
            if (isZoomed()) {
                applyCentered(baseScale);
                scale = baseScale;
            } else {
                float target = Math.min(baseScale * MAX_ZOOM_FACTOR, baseScale * 2f);
                matrix.postScale(target / scale, target / scale, e.getX(), e.getY());
                scale = target;
                setImageMatrix(matrix);
                drag(0, 0);
            }
            return true;
        }
    }
}

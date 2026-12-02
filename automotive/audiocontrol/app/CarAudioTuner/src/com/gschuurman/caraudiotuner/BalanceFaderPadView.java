package com.gschuurman.caraudiotuner;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * Balance and fader in one pad: the four seats of the car seen from above (front at the top) with
 * a dot where the sound is centred. Dragging the dot sets both; it snaps to whole steps
 * (-STEPS..STEPS each way). Tapping the ring in the middle centres it. Left is always the car's
 * left, also in right-to-left languages.
 */
public final class BalanceFaderPadView extends View {
    /** Called while dragging (fromUser) and after reset; balance < 0 is left, fader > 0 is front. */
    public interface OnChangeListener {
        void onChange(int balance, int fader);
    }

    private static final int STEPS = CarAudioParams.BALANCE_FADER_STEPS;

    private final float mDensity;
    private final Paint mSeat = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mGrid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mDot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mHalo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF mArea = new RectF();
    private final RectF mTmp = new RectF();
    private final int mTouchSlop;

    private int mBalance, mFader;
    private OnChangeListener mListener;
    private float mDownX, mDownY;
    private boolean mDragging;

    public BalanceFaderPadView(Context context, AttributeSet attrs) {
        super(context, attrs);
        mDensity = getResources().getDisplayMetrics().density;
        mTouchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        final TypedArray a = context.obtainStyledAttributes(new int[] {
                android.R.attr.colorAccent, android.R.attr.textColorSecondary});
        final int accent = a.getColor(0, 0xff4285f4);
        final int secondary = a.getColor(1, 0xb3ffffff);
        a.recycle();

        mSeat.setStyle(Paint.Style.STROKE);
        mSeat.setStrokeWidth(2 * mDensity);
        mSeat.setColor(secondary);
        mGrid.setStyle(Paint.Style.STROKE);
        mGrid.setStrokeWidth(1 * mDensity);
        mGrid.setColor(secondary);
        mGrid.setAlpha(50);
        mDot.setColor(accent);
        mHalo.setColor(accent);
        mHalo.setAlpha(70);
        mRing.setStyle(Paint.Style.STROKE);
        mRing.setStrokeWidth(3 * mDensity);
        mRing.setColor(secondary);
        setFocusable(false);
    }

    public void setOnChangeListener(OnChangeListener listener) {
        mListener = listener;
    }

    /** Shows a position without calling the listener. */
    public void setPosition(int balance, int fader) {
        mBalance = clamp(balance);
        mFader = clamp(fader);
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        // Square, as large as allowed.
        final int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
        final int size = Math.min(w, h);
        setMeasuredDimension(MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY ? w : size,
                MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY ? h : size);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        final float size = Math.min(w, h) - 2 * dotRadius() * 1.6f;
        mArea.set((w - size) / 2, (h - size) / 2, (w + size) / 2, (h + size) / 2);
    }

    private float dotRadius() {
        return 14 * mDensity;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        final float cell = mArea.width() / 2;

        // Grid: one line per step, faint
        for (int i = -STEPS; i <= STEPS; i += 2) {
            final float x = xOf(i), y = yOf(i);
            canvas.drawLine(x, mArea.top, x, mArea.bottom, mGrid);
            canvas.drawLine(mArea.left, y, mArea.right, y, mGrid);
        }

        // Four seats, facing up (front of the car)
        for (int col = 0; col < 2; ++col) {
            for (int row = 0; row < 2; ++row) {
                drawSeat(canvas, mArea.left + col * cell, mArea.top + row * cell, cell);
            }
        }

        // Centre ring (tap to centre)
        final float cx = mArea.centerX(), cy = mArea.centerY();
        canvas.drawCircle(cx, cy, centerRadius(), mRing);
        canvas.drawCircle(cx, cy, centerRadius() * 0.4f, mRing);

        // The dot
        final float x = xOf(mBalance), y = yOf(mFader);
        canvas.drawCircle(x, y, dotRadius() * 1.6f, mHalo);
        canvas.drawCircle(x, y, dotRadius(), mDot);
    }

    private float centerRadius() {
        return mArea.width() * 0.06f;
    }

    /** A seat seen from above in a cell: headrest, backrest and cushion. */
    private void drawSeat(Canvas canvas, float left, float top, float cell) {
        final float w = cell * 0.46f, x = left + (cell - w) / 2;
        final float t = top + cell * 0.12f;
        final float r = w * 0.18f;
        // Headrest
        mTmp.set(x + w * 0.28f, t, x + w * 0.72f, t + cell * 0.08f);
        canvas.drawRoundRect(mTmp, r / 2, r / 2, mSeat);
        // Backrest
        mTmp.set(x, t + cell * 0.11f, x + w, t + cell * 0.36f);
        canvas.drawRoundRect(mTmp, r, r, mSeat);
        // Cushion
        mTmp.set(x + w * 0.06f, t + cell * 0.38f, x + w * 0.94f, t + cell * 0.72f);
        canvas.drawRoundRect(mTmp, r, r, mSeat);
    }

    private float xOf(int balance) {
        return mArea.centerX() + balance * mArea.width() / (2f * STEPS);
    }

    private float yOf(int fader) {
        return mArea.centerY() - fader * mArea.height() / (2f * STEPS);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!isEnabled()) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mDownX = e.getX();
                mDownY = e.getY();
                mDragging = false;
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!mDragging && Math.hypot(e.getX() - mDownX, e.getY() - mDownY) > mTouchSlop) {
                    mDragging = true;
                }
                if (mDragging) moveTo(e.getX(), e.getY());
                return true;
            case MotionEvent.ACTION_UP:
                if (!mDragging) {
                    final float dx = e.getX() - mArea.centerX(), dy = e.getY() - mArea.centerY();
                    if (Math.hypot(dx, dy) <= centerRadius() * 1.5f) {
                        change(0, 0);
                    } else {
                        moveTo(e.getX(), e.getY());  // A tap elsewhere puts the dot there
                    }
                    performClick();
                }
                mDragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                mDragging = false;
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    private void moveTo(float x, float y) {
        final int balance = Math.round((x - mArea.centerX()) / mArea.width() * 2 * STEPS);
        final int fader = Math.round((mArea.centerY() - y) / mArea.height() * 2 * STEPS);
        change(balance, fader);
    }

    private void change(int balance, int fader) {
        balance = clamp(balance);
        fader = clamp(fader);
        if (balance == mBalance && fader == mFader) return;
        mBalance = balance;
        mFader = fader;
        invalidate();
        if (mListener != null) mListener.onChange(balance, fader);
    }

    private static int clamp(int v) {
        return Math.max(-STEPS, Math.min(STEPS, v));
    }
}

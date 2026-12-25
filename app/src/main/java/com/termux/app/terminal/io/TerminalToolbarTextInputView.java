package com.termux.app.terminal.io;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.AttributeSet;
import android.widget.EditText;

import androidx.annotation.Nullable;

/**
 * Toolbar text-input view that adopts the active terminal palette and restores the app-theme
 * appearance when terminal colors are unavailable.
 */
public final class TerminalToolbarTextInputView extends EditText {

    private final Drawable mOriginalBackground;
    private final int mOriginalPaddingLeft;
    private final int mOriginalPaddingTop;
    private final int mOriginalPaddingRight;
    private final int mOriginalPaddingBottom;
    private final int mOriginalTextColor;
    private final int mOriginalHintColor;
    private final int mOriginalHighlightColor;
    private final Drawable mOriginalCursorDrawable;
    private final Drawable mOriginalSelectHandle;
    private final Drawable mOriginalSelectHandleLeft;
    private final Drawable mOriginalSelectHandleRight;

    private int mAppliedBorderColor;
    private int mAppliedFocusedBorderColor;

    public TerminalToolbarTextInputView(Context context, AttributeSet attrs) {
        super(context, attrs);
        mOriginalBackground = getBackground();
        mOriginalPaddingLeft = getPaddingLeft();
        mOriginalPaddingTop = getPaddingTop();
        mOriginalPaddingRight = getPaddingRight();
        mOriginalPaddingBottom = getPaddingBottom();
        mOriginalTextColor = getCurrentTextColor();
        mOriginalHintColor = getCurrentHintTextColor();
        mOriginalHighlightColor = getHighlightColor();
        mOriginalCursorDrawable = getTextCursorDrawable();
        mOriginalSelectHandle = getTextSelectHandle();
        mOriginalSelectHandleLeft = getTextSelectHandleLeft();
        mOriginalSelectHandleRight = getTextSelectHandleRight();
    }

    public void applyTerminalColors(@Nullable ExtraKeysThemeColors colors) {
        if (colors == null) {
            resetToThemeColors();
            return;
        }

        setTextColor(colors.textColor);
        setHintTextColor(colors.hintColor);
        setHighlightColor(colors.selectionColor);
        setTextCursorDrawable(createCursorDrawable(colors.cursorColor));
        if (mOriginalSelectHandle != null)
            setTextSelectHandle(tintDrawable(mOriginalSelectHandle, colors.cursorColor));
        if (mOriginalSelectHandleLeft != null)
            setTextSelectHandleLeft(tintDrawable(mOriginalSelectHandleLeft, colors.cursorColor));
        if (mOriginalSelectHandleRight != null)
            setTextSelectHandleRight(tintDrawable(mOriginalSelectHandleRight, colors.cursorColor));
        setBackground(createBackground(colors.backgroundColor, colors.borderColor,
            colors.focusedBorderColor));
        // setBackground may replace the explicit XML padding.
        setPadding(mOriginalPaddingLeft, mOriginalPaddingTop,
            mOriginalPaddingRight, mOriginalPaddingBottom);
        mAppliedBorderColor = colors.borderColor;
        mAppliedFocusedBorderColor = colors.focusedBorderColor;
    }

    public void resetToThemeColors() {
        setTextColor(mOriginalTextColor);
        setHintTextColor(mOriginalHintColor);
        setHighlightColor(mOriginalHighlightColor);
        setTextCursorDrawable(mOriginalCursorDrawable);
        if (mOriginalSelectHandle != null) setTextSelectHandle(mOriginalSelectHandle);
        if (mOriginalSelectHandleLeft != null) setTextSelectHandleLeft(mOriginalSelectHandleLeft);
        if (mOriginalSelectHandleRight != null) setTextSelectHandleRight(mOriginalSelectHandleRight);
        setBackground(mOriginalBackground);
        setPadding(mOriginalPaddingLeft, mOriginalPaddingTop,
            mOriginalPaddingRight, mOriginalPaddingBottom);
        mAppliedBorderColor = 0;
        mAppliedFocusedBorderColor = 0;
    }

    public int getBorderColor() {
        return mAppliedBorderColor;
    }

    public int getFocusedBorderColor() {
        return mAppliedFocusedBorderColor;
    }

    private Drawable createBackground(int fillColor, int borderColor, int focusedBorderColor) {
        int strokeWidth = Math.max(1, Math.round(getResources().getDisplayMetrics().density));
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused},
            createBorderDrawable(fillColor, focusedBorderColor, strokeWidth));
        states.addState(new int[]{},
            createBorderDrawable(fillColor, borderColor, strokeWidth));
        return states;
    }

    private static Drawable createBorderDrawable(int fillColor, int strokeColor, int strokeWidth) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setColor(fillColor);
        drawable.setStroke(strokeWidth, strokeColor);
        return drawable;
    }

    private Drawable createCursorDrawable(int color) {
        float density = getResources().getDisplayMetrics().density;
        int width = Math.max(1, Math.round(2 * density));
        GradientDrawable cursor = new GradientDrawable();
        cursor.setShape(GradientDrawable.RECTANGLE);
        cursor.setColor(color);
        cursor.setSize(width, width);
        cursor.setCornerRadius(density);
        return cursor;
    }

    private Drawable tintDrawable(Drawable original, int color) {
        Drawable.ConstantState state = original.getConstantState();
        if (state == null) return original;
        Drawable copy = state.newDrawable(getResources()).mutate();
        copy.setTint(color);
        return copy;
    }

}

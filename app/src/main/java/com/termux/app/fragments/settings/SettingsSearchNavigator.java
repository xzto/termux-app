package com.termux.app.fragments.settings;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroupAdapter;
import androidx.recyclerview.widget.RecyclerView;

public final class SettingsSearchNavigator {

    public static final String ARG_TARGET_PREFERENCE_KEY =
        "com.termux.app.fragments.settings.TARGET_PREFERENCE_KEY";

    private static final int HIGHLIGHT_ALPHA = 0x59;
    private static final long HIGHLIGHT_DURATION_MS = 1300;
    private static final int MAX_ROW_WAIT_ATTEMPTS = 40;
    private static final long ROW_WAIT_INTERVAL_MS = 50;

    private SettingsSearchNavigator() {}

    public static void scrollToTargetPreference(@NonNull PreferenceFragmentCompat fragment) {
        Bundle arguments = fragment.getArguments();
        String key = arguments == null ? null : arguments.getString(ARG_TARGET_PREFERENCE_KEY);
        if (key == null || key.isEmpty()) return;

        RecyclerView list = fragment.getListView();
        if (list == null) return;
        Preference target = fragment.findPreference(key);
        if (target == null) return;
        RecyclerView.Adapter<?> adapter = list.getAdapter();
        if (!(adapter instanceof PreferenceGroupAdapter)) return;
        int position = ((PreferenceGroupAdapter) adapter).getPreferenceAdapterPosition(target);
        if (position == RecyclerView.NO_POSITION) return;

        list.scrollToPosition(position);
        waitForRow(fragment, list, position, 0);
    }

    private static void waitForRow(@NonNull PreferenceFragmentCompat fragment,
                                   @NonNull RecyclerView list, int position, int attempt) {
        if (!fragment.isAdded() || fragment.getView() == null) return;
        RecyclerView.ViewHolder holder = list.findViewHolderForAdapterPosition(position);
        if (holder != null) {
            highlightRow(holder.itemView);
            return;
        }
        if (attempt < MAX_ROW_WAIT_ATTEMPTS) {
            list.postDelayed(() -> waitForRow(fragment, list, position, attempt + 1),
                ROW_WAIT_INTERVAL_MS);
        }
    }

    static void highlightRow(@NonNull View row) {
        Drawable highlight = createHighlightDrawable(row.getContext());
        final Runnable restore;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Drawable previousForeground = row.getForeground();
            row.setForeground(highlight);
            restore = () -> {
                if (row.getForeground() == highlight) row.setForeground(previousForeground);
            };
        } else {
            highlight.setBounds(0, 0, row.getWidth(), row.getHeight());
            row.getOverlay().add(highlight);
            restore = () -> row.getOverlay().remove(highlight);
        }

        new RowHighlight(row, highlight, restore).start();
    }

    private static final class RowHighlight implements Runnable,
        View.OnAttachStateChangeListener {

        private final View mRow;
        private final Runnable mRestore;
        private final ObjectAnimator mAnimator;
        private boolean mCleanedUp;

        RowHighlight(@NonNull View row, @NonNull Drawable highlight,
                     @NonNull Runnable restore) {
            mRow = row;
            mRestore = restore;
            mAnimator = ObjectAnimator.ofInt(highlight, "alpha", 0xFF, 0);
            mAnimator.setDuration(HIGHLIGHT_DURATION_MS);
            mAnimator.setInterpolator(new DecelerateInterpolator());
        }

        void start() {
            mRow.addOnAttachStateChangeListener(this);
            mAnimator.start();
            mRow.postDelayed(this, HIGHLIGHT_DURATION_MS);
        }

        @Override
        public void run() {
            cleanUp();
        }

        @Override
        public void onViewAttachedToWindow(View v) {}

        @Override
        public void onViewDetachedFromWindow(View v) {
            cleanUp();
        }

        private void cleanUp() {
            if (mCleanedUp) return;
            mCleanedUp = true;
            mRow.removeCallbacks(this);
            mRow.removeOnAttachStateChangeListener(this);
            mAnimator.cancel();
            mRestore.run();
        }
    }

    private static Drawable createHighlightDrawable(@NonNull Context context) {
        int accent = resolveThemeColor(context, android.R.attr.colorAccent);
        if (accent == 0) {
            accent = resolveThemeColor(context, android.R.attr.colorControlActivated);
        }
        if (accent == 0) {
            accent = resolveThemeColor(context, android.R.attr.colorPrimary);
        }
        if (accent == 0) accent = Color.GRAY;
        GradientDrawable highlight = new GradientDrawable();
        highlight.setColor(Color.argb(HIGHLIGHT_ALPHA,
            Color.red(accent), Color.green(accent), Color.blue(accent)));
        return highlight;
    }

    private static int resolveThemeColor(@NonNull Context context, int attr) {
        TypedValue value = new TypedValue();
        if (!context.getTheme().resolveAttribute(attr, value, true)) return 0;
        if (value.type >= TypedValue.TYPE_FIRST_COLOR_INT
            && value.type <= TypedValue.TYPE_LAST_COLOR_INT) {
            return value.data;
        }
        if (value.resourceId != 0) {
            return ContextCompat.getColor(context, value.resourceId);
        }
        return 0;
    }

}

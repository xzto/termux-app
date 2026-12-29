package com.termux.terminal;

import android.content.Context;
import android.graphics.Insets;
import android.view.WindowInsets;

import com.termux.app.TerminalTestProperties;
import com.termux.app.TermuxActivity;
import com.termux.app.terminal.TermuxActivityRootView;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.lang.reflect.Field;

@RunWith(RobolectricTestRunner.class)
public class TermuxActivityInsetsTest {

    private TermuxAppSharedProperties mProperties;

    @Before
    public void setUp() throws Exception {
        mProperties = TerminalTestProperties.install(RuntimeEnvironment.getApplication());
    }

    @After
    public void tearDown() throws Exception {
        TerminalTestProperties.restore();
    }

    @Test
    public void regainingWindowFocusReappliesSystemBarInsets() throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).create().get();
        RecordingRootView rootView = new RecordingRootView(activity);
        setField(activity, "mTermuxActivityRootView", rootView);

        activity.onWindowFocusChanged(true);

        Assert.assertTrue(rootView.mInsetsRequested);
    }

    @Test
    public void losingWindowFocusDoesNotRequestInsets() throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).create().get();
        RecordingRootView rootView = new RecordingRootView(activity);
        setField(activity, "mTermuxActivityRootView", rootView);

        activity.onWindowFocusChanged(false);

        Assert.assertFalse(rootView.mInsetsRequested);
    }

    @Test
    public void fitsSystemWindowsKeepsExtraKeysAboveGestureAreaWhenNavBarInsetIsZero() {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        TermuxActivityRootView rootView = new TermuxActivityRootView(activity);
        rootView.setFitsSystemWindows(true);
        WindowInsets insets = new WindowInsets.Builder()
            .setSystemWindowInsets(Insets.of(0, 88, 0, 0))
            .setSystemGestureInsets(Insets.of(0, 0, 0, 65))
            .setMandatorySystemGestureInsets(Insets.of(0, 0, 0, 65))
            .build();

        new TermuxActivityRootView.WindowInsetsListener().onApplyWindowInsets(rootView, insets);

        Assert.assertTrue(rootView.getPaddingBottom() >= 65);
    }

    private static final class RecordingRootView extends TermuxActivityRootView {
        boolean mInsetsRequested;

        RecordingRootView(Context context) {
            super(context);
        }

        @Override
        public void requestApplyInsets() {
            mInsetsRequested = true;
            super.requestApplyInsets();
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

}

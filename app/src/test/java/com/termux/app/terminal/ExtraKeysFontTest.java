package com.termux.app.terminal;

import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.PopupWindow;

import com.google.android.material.button.MaterialButton;
import com.termux.app.TerminalTestProperties;
import com.termux.app.TermuxActivity;
import com.termux.app.terminal.io.TerminalToolbarViewPager;
import com.termux.app.terminal.io.TermuxTerminalExtraKeys;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences;
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties;
import com.termux.shared.theme.NightMode;
import com.termux.terminal.TerminalColors;
import com.termux.view.TerminalView;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.lang.reflect.Field;

@RunWith(RobolectricTestRunner.class)
public class ExtraKeysFontTest {

    private TermuxAppSharedProperties mProperties;
    private int[] mOriginalDefaults;
    private String mPreviousNightMode;

    @Before
    public void setUp() throws Exception {
        mProperties = TerminalTestProperties.install(RuntimeEnvironment.getApplication());
    }

    @After
    public void tearDown() throws Exception {
        TerminalTestProperties.restore();
        if (mOriginalDefaults != null) {
            TerminalColors.COLOR_SCHEME.setDefaultColors(mOriginalDefaults);
            mOriginalDefaults = null;
        }
        if (mPreviousNightMode != null) {
            NightMode.setAppNightMode(mPreviousNightMode);
            mPreviousNightMode = null;
        }
    }

    private static ExtraKeysInfo extraKeysInfo() throws Exception {
        return new ExtraKeysInfo("[[\"ESC\",\"CTRL\"],[\"1\",\"SHIFT\"]]",
            ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
            ExtraKeysConstants.CONTROL_CHARS_ALIASES);
    }

    private static void assertButtonsUseTypeface(ExtraKeysView view, Typeface typeface, float textSize) {
        Assert.assertTrue(view.getChildCount() > 0);
        for (int i = 0; i < view.getChildCount(); i++) {
            Button button = (Button) view.getChildAt(i);
            Assert.assertSame(typeface, button.getTypeface());
            Assert.assertEquals(textSize, button.getTextSize(), 0f);
        }
    }

    @Test
    public void buttonTypefaceAppliesToExistingReloadedAndNullButtonsWithoutChangingTextSize() throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        ExtraKeysView view = new ExtraKeysView(activity, null);
        view.reload(extraKeysInfo(), 100f);
        Assert.assertSame(Typeface.MONOSPACE, ((Button) view.getChildAt(0)).getTypeface());
        float textSize = ((Button) view.getChildAt(0)).getTextSize();

        Typeface typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL);
        view.setButtonTypeface(typeface);
        Assert.assertSame(typeface, view.getButtonTypeface());
        assertButtonsUseTypeface(view, typeface, textSize);

        view.reload(extraKeysInfo(), 100f);
        assertButtonsUseTypeface(view, typeface, textSize);

        view.setButtonTypeface(null);
        Assert.assertSame(Typeface.MONOSPACE, view.getButtonTypeface());
        assertButtonsUseTypeface(view, Typeface.MONOSPACE, textSize);
    }

    @Test
    public void specialButtonsUseButtonTypefaceOnCreateAndUpdate() throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        ExtraKeysView view = new ExtraKeysView(activity, null);
        Typeface typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL);
        view.setButtonTypeface(typeface);
        MaterialButton ctrl = view.createSpecialButton("CTRL", true);
        Assert.assertNotNull(ctrl);
        Assert.assertSame(typeface, ctrl.getTypeface());

        Typeface other = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL);
        view.setButtonTypeface(other);
        Assert.assertSame(other, ctrl.getTypeface());
    }

    @Test
    public void popupButtonUsesAndUpdatesButtonTypeface() throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        ExtraKeysView view = new ExtraKeysView(activity, null);
        Typeface typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL);
        view.setButtonTypeface(typeface);
        view.reload(new ExtraKeysInfo("[[{\"key\":\"1\",\"popup\":{\"key\":\"UP\"}}]]",
            ExtraKeysConstants.EXTRA_KEY_DISPLAY_MAPS.DEFAULT_CHAR_DISPLAY,
            ExtraKeysConstants.CONTROL_CHARS_ALIASES), 100f);
        int width = 360;
        int height = 120;
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, width, height);

        Button button = (Button) view.getChildAt(0);
        MotionEvent down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN,
            button.getWidth() / 2f, button.getHeight() / 2f, 0);
        button.dispatchTouchEvent(down);
        down.recycle();
        MotionEvent move = MotionEvent.obtain(0, 10, MotionEvent.ACTION_MOVE,
            button.getWidth() / 2f, -10f, 0);
        button.dispatchTouchEvent(move);
        move.recycle();

        PopupWindow popup = (PopupWindow) getField(ExtraKeysView.class, view, "mPopupWindow");
        Assert.assertNotNull(popup);
        View content = popup.getContentView();
        Assert.assertTrue(content instanceof MaterialButton);
        Assert.assertSame(typeface, ((MaterialButton) content).getTypeface());

        Typeface other = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL);
        view.setButtonTypeface(other);
        Assert.assertSame(other, ((MaterialButton) content).getTypeface());
        view.dismissPopup();
    }

    @Test
    public void missingFontFileFallsBackToMonospaceForExtraKeys() throws Exception {
        mOriginalDefaults = TerminalColors.COLOR_SCHEME.mDefaultColors.clone();
        mPreviousNightMode = NightMode.getAppNightMode().getName();
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        setField(TermuxActivity.class, activity, "mIsVisible", true);
        setField(TermuxActivity.class, activity, "mPreferences", TermuxAppSharedPreferences.build(activity, true));
        setField(TermuxActivity.class, activity, "mProperties", mProperties);
        TerminalView terminalView = new TerminalView(activity, null);
        terminalView.setTextSize(12);
        setField(TermuxActivity.class, activity, "mTerminalView", terminalView);

        ExtraKeysView view = new ExtraKeysView(activity, null);
        activity.setExtraKeysView(view);
        view.reload(extraKeysInfo(), 100f);
        float textSize = ((Button) view.getChildAt(0)).getTextSize();
        view.setButtonTypeface(Typeface.create(Typeface.SERIF, Typeface.NORMAL));

        File missingFont = new File(activity.getCacheDir(), "missing-extrakeys-font.ttf");
        Assert.assertFalse(missingFont.exists());
        TermuxTerminalSessionActivityClient client =
            new TermuxTerminalSessionActivityClient(activity) {
                @Override
                File getFontFile() {
                    return missingFont;
                }
            };
        client.checkForFontAndColors();

        assertButtonsUseTypeface(view, Typeface.MONOSPACE, textSize);
    }

    @Test
    public void toolbarPageCreationAppliesClientTypeface() throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        setField(TermuxActivity.class, activity, "mProperties", mProperties);
        TerminalView terminalView = new TerminalView(activity, null);
        setField(TermuxActivity.class, activity, "mTerminalView", terminalView);
        TermuxTerminalSessionActivityClient client = new TermuxTerminalSessionActivityClient(activity);
        Typeface typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL);
        setField(TermuxTerminalSessionActivityClient.class, client, "mTerminalTypeface", typeface);
        setField(TermuxActivity.class, activity, "mTermuxTerminalSessionActivityClient", client);
        TermuxTerminalExtraKeys extraKeys = new TermuxTerminalExtraKeys(activity, terminalView, null, client);
        setField(TermuxActivity.class, activity, "mTermuxTerminalExtraKeys", extraKeys);

        TerminalToolbarViewPager.PageAdapter adapter =
            new TerminalToolbarViewPager.PageAdapter(activity, null);
        FrameLayout container = new FrameLayout(activity);
        View page = (View) adapter.instantiateItem(container, 0);
        Assert.assertTrue(page instanceof ExtraKeysView);
        ExtraKeysView view = (ExtraKeysView) page;
        Assert.assertSame(view, activity.getExtraKeysView());
        float textSize = ((Button) view.getChildAt(0)).getTextSize();
        assertButtonsUseTypeface(view, typeface, textSize);
    }

    private static void setField(Class<?> clazz, Object target, String name, Object value) throws Exception {
        Field field = clazz.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object getField(Class<?> clazz, Object target, String name) throws Exception {
        Field field = clazz.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

}

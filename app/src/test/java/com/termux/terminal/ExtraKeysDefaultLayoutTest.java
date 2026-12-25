package com.termux.terminal;

import android.view.View;
import android.widget.Button;

import com.termux.app.TermuxActivity;
import com.termux.shared.termux.extrakeys.ExtraKeyButton;
import com.termux.shared.termux.extrakeys.ExtraKeysConstants;
import com.termux.shared.termux.extrakeys.ExtraKeysInfo;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;

@RunWith(RobolectricTestRunner.class)
public class ExtraKeysDefaultLayoutTest {

    private static ExtraKeysInfo defaultInfo() throws Exception {
        return new ExtraKeysInfo(TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS,
            TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE,
            ExtraKeysConstants.CONTROL_CHARS_ALIASES);
    }

    private static int indexOfKey(ExtraKeyButton[] row, String key) {
        for (int i = 0; i < row.length; i++) {
            if (key.equals(row[i].getKey())) return i;
        }
        return -1;
    }

    @Test
    public void defaultMatrixHasBalancedRowsWithShiftAndNavigationLabels() throws Exception {
        ExtraKeyButton[][] matrix = defaultInfo().getMatrix();
        Assert.assertEquals(2, matrix.length);
        Assert.assertEquals(matrix[0].length, matrix[1].length);

        int shift = indexOfKey(matrix[1], "SHIFT");
        int pgdn = indexOfKey(matrix[1], "PGDN");
        int pgup = indexOfKey(matrix[0], "PGUP");
        Assert.assertTrue(shift >= 0);
        Assert.assertTrue(pgdn >= 0);
        Assert.assertTrue(pgup >= 0);
        Assert.assertEquals("SHIFT", matrix[1][shift].getDisplay());
        Assert.assertEquals("PGDN", matrix[1][pgdn].getDisplay());
        Assert.assertEquals("PGUP", matrix[0][pgup].getDisplay());
        for (ExtraKeyButton[] row : matrix) {
            for (ExtraKeyButton button : row) {
                Assert.assertFalse(button.getKey().isEmpty());
                Assert.assertFalse(button.getDisplay().trim().isEmpty());
            }
        }
    }

    @Test
    public void defaultLayoutFillsWidthWithoutEmptyColumnOrLabelClipping() throws Exception {
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        ExtraKeysView view = new ExtraKeysView(activity, null);
        ExtraKeysInfo info = defaultInfo();
        view.reload(info, 100f);

        int width = 360;
        int height = 120;
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, width, height);

        int columns = info.getMatrix()[0].length;
        Assert.assertEquals(2, view.getRowCount());
        Assert.assertEquals(columns, view.getColumnCount());
        Assert.assertEquals(columns * 2, view.getChildCount());

        for (int row = 0; row < 2; row++) {
            int rowLeft = Integer.MAX_VALUE;
            int rowRight = Integer.MIN_VALUE;
            int firstWidth = -1;
            for (int col = 0; col < columns; col++) {
                Button button = (Button) view.getChildAt(row * columns + col);
                Assert.assertTrue("button width", button.getWidth() > 0);
                if (firstWidth < 0) firstWidth = button.getWidth();
                Assert.assertTrue("equal width in row " + row,
                    Math.abs(button.getWidth() - firstWidth) <= 1);
                String label = button.getText().toString();
                Assert.assertFalse(label.trim().isEmpty());
                Assert.assertTrue("label fits: " + label,
                    button.getPaint().measureText(label) <= button.getWidth());
                rowLeft = Math.min(rowLeft, button.getLeft());
                rowRight = Math.max(rowRight, button.getRight());
            }
            Assert.assertEquals(view.getPaddingLeft(), rowLeft);
            Assert.assertEquals(width - view.getPaddingRight(), rowRight);
        }
    }

}

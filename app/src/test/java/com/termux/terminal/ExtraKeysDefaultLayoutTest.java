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
    public void defaultMatrixHasBalancedRowsWithNavigationLabels() throws Exception {
        ExtraKeyButton[][] matrix = defaultInfo().getMatrix();
        Assert.assertEquals(2, matrix.length);
        Assert.assertEquals(7, matrix[0].length);
        Assert.assertEquals(7, matrix[1].length);

        Assert.assertEquals(0, indexOfKey(matrix[0], "ESC"));
        Assert.assertEquals(1, indexOfKey(matrix[0], "/"));
        Assert.assertEquals(2, indexOfKey(matrix[0], "-"));
        Assert.assertEquals(3, indexOfKey(matrix[0], "HOME"));
        Assert.assertEquals(4, indexOfKey(matrix[0], "UP"));
        Assert.assertEquals(5, indexOfKey(matrix[0], "END"));
        Assert.assertEquals(6, indexOfKey(matrix[0], "PGUP"));
        Assert.assertEquals(0, indexOfKey(matrix[1], "TAB"));
        Assert.assertEquals(1, indexOfKey(matrix[1], "CTRL"));
        Assert.assertEquals(2, indexOfKey(matrix[1], "ALT"));
        Assert.assertEquals(3, indexOfKey(matrix[1], "LEFT"));
        Assert.assertEquals(4, indexOfKey(matrix[1], "DOWN"));
        Assert.assertEquals(5, indexOfKey(matrix[1], "RIGHT"));
        Assert.assertEquals(6, indexOfKey(matrix[1], "PGDN"));

        for (ExtraKeyButton[] row : matrix) {
            for (ExtraKeyButton button : row) {
                Assert.assertFalse(button.getKey().isEmpty());
                Assert.assertFalse(button.getDisplay().trim().isEmpty());
            }
        }
    }

    @Test
    public void customLayoutFillsWidthWithoutEmptyColumnOrLabelClipping() throws Exception {
        ExtraKeysInfo info = new ExtraKeysInfo(
            "[['ESC','/','SHIFT','HOME','PGDN','PGUP','END'], ['TAB','CTRL','ALT','LEFT','DOWN','UP','RIGHT']]",
            TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE,
            ExtraKeysConstants.CONTROL_CHARS_ALIASES);
        TermuxActivity activity = Robolectric.buildActivity(TermuxActivity.class).get();
        ExtraKeysView view = new ExtraKeysView(activity, null);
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

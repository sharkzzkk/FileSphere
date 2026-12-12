package io.github.abdurazaaqmohammed.feature.system.shell;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.graphics.Rect;
import androidx.core.widget.NestedScrollView;

/** Text selection/input focus must not move the terminal viewport. */
public final class TerminalOutputScrollView extends NestedScrollView {
    public TerminalOutputScrollView(Context context) { super(context); }
    public TerminalOutputScrollView(Context context, AttributeSet attrs) { super(context, attrs); }
    public TerminalOutputScrollView(Context context, AttributeSet attrs, int style) {
        super(context, attrs, style);
    }

    @Override public boolean requestChildRectangleOnScreen(View child, Rect rectangle, boolean immediate) {
        return false;
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int previousX = getScrollX();
        int previousY = getScrollY();
        super.onLayout(changed, left, top, right, bottom);
        // Clear any deferred focus-driven scroll; the Activity resolves its character anchor at pre-draw.
        scrollTo(previousX, previousY);
    }

    @Override public void requestChildFocus(View child, View focused) {
        int previousX = getScrollX();
        int previousY = getScrollY();
        // Propagate focus normally, but undo NestedScrollView's automatic scroll before drawing.
        super.requestChildFocus(child, focused);
        scrollTo(previousX, previousY);
    }
}

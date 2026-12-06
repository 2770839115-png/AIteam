package com.workstation.mobile;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

/**
 * Only intercepts pull-to-refresh gestures starting within the top 72dp of the screen,
 * so scrolling inside chat history never accidentally reloads the page.
 */
public class TopZoneSwipeRefreshLayout extends SwipeRefreshLayout {

    private final float topZonePx;
    private boolean startedInTopZone = false;

    public TopZoneSwipeRefreshLayout(Context context) {
        this(context, null);
    }

    public TopZoneSwipeRefreshLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        topZonePx = 72f * context.getResources().getDisplayMetrics().density;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_DOWN) {
            startedInTopZone = ev.getY() <= topZonePx;
        }
        if (!startedInTopZone) {
            return false;
        }
        return super.onInterceptTouchEvent(ev);
    }
}

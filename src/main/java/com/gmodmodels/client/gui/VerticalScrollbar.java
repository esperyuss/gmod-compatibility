package com.gmodmodels.client.gui;

/**
 * Pure-Java geometry and mouse-drag state helper for vertical menu scrollbars.
 *
 * <p>Supports grabbing anywhere on the thumb without jumping, clicking directly on the track
 * to center the thumb there, and smooth clamped dragging up and down across the full track.
 */
final class VerticalScrollbar {
    record Thumb(int y, int height, int trackRange) {
    }

    private boolean dragging;
    private double grabOffsetY;

    boolean isDragging() {
        return dragging;
    }

    void reset() {
        dragging = false;
        grabOffsetY = 0.0;
    }

    static Thumb computeThumb(
            int trackTop,
            int trackHeight,
            int maxScroll,
            int minThumbHeight,
            int scrollOffset
    ) {
        int safeTrackH = Math.max(1, trackHeight);
        int safeMaxScroll = Math.max(0, maxScroll);
        int effectiveMinThumb = Math.min(safeTrackH, Math.max(1, minThumbHeight));
        long totalContentH = (long) safeTrackH + safeMaxScroll;
        int thumbH = safeMaxScroll == 0
                ? safeTrackH
                : (int) Math.min(safeTrackH, Math.max(effectiveMinThumb, ((long) safeTrackH * safeTrackH) / totalContentH));
        int trackRange = Math.max(0, safeTrackH - thumbH);
        int clampedOffset = Math.max(0, Math.min(safeMaxScroll, scrollOffset));
        int thumbY = (safeMaxScroll == 0 || trackRange == 0)
                ? trackTop
                : trackTop + (int) Math.round(((double) clampedOffset * trackRange) / safeMaxScroll);
        return new Thumb(thumbY, thumbH, trackRange);
    }

    static boolean isInHitbox(
            double mouseX,
            double mouseY,
            int hitLeft,
            int hitRight,
            int trackTop,
            int trackBottom
    ) {
        return mouseX >= hitLeft && mouseX <= hitRight
                && mouseY >= trackTop && mouseY <= trackBottom;
    }

    int beginDrag(
            double mouseY,
            int trackTop,
            int trackHeight,
            int maxScroll,
            int minThumbHeight,
            int currentScrollOffset
    ) {
        int safeMaxScroll = Math.max(0, maxScroll);
        if (safeMaxScroll == 0) {
            reset();
            return 0;
        }
        int clampedCurrent = Math.max(0, Math.min(safeMaxScroll, currentScrollOffset));
        Thumb thumb = computeThumb(trackTop, trackHeight, safeMaxScroll, minThumbHeight, clampedCurrent);
        dragging = true;
        if (mouseY >= thumb.y() && mouseY <= thumb.y() + thumb.height()) {
            // Preserve cursor anchor inside the thumb so grabbing it never jumps
            grabOffsetY = mouseY - thumb.y();
            return clampedCurrent;
        }
        // Clicked on the track outside the thumb: center thumb on the cursor
        grabOffsetY = thumb.height() * 0.5;
        return computeScrollOffset(mouseY, trackTop, thumb.trackRange(), safeMaxScroll);
    }

    int dragTo(
            double mouseY,
            int trackTop,
            int trackHeight,
            int maxScroll,
            int minThumbHeight
    ) {
        int safeMaxScroll = Math.max(0, maxScroll);
        if (!dragging || safeMaxScroll == 0) {
            return 0;
        }
        Thumb thumb = computeThumb(trackTop, trackHeight, safeMaxScroll, minThumbHeight, 0);
        return computeScrollOffset(mouseY, trackTop, thumb.trackRange(), safeMaxScroll);
    }

    boolean endDrag() {
        if (!dragging) {
            return false;
        }
        reset();
        return true;
    }

    private int computeScrollOffset(double mouseY, int trackTop, int trackRange, int maxScroll) {
        if (maxScroll <= 0 || trackRange <= 0) {
            return 0;
        }
        double ratio = (mouseY - grabOffsetY - trackTop) / trackRange;
        double clamped = Math.max(0.0, Math.min(1.0, ratio));
        return Math.max(0, Math.min(maxScroll, (int) Math.round(clamped * maxScroll)));
    }
}

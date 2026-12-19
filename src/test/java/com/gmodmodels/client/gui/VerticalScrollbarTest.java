package com.gmodmodels.client.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Headless JUnit 5 tests for {@link VerticalScrollbar} thumb geometry and mouse dragging.
 */
class VerticalScrollbarTest {

    @Test
    void computeThumbClampsBoundsAndHandlesOverflowAndTinyTracks() {
        VerticalScrollbar.Thumb top = VerticalScrollbar.computeThumb(10, 100, 300, 16, -50);
        assertEquals(10, top.y());
        assertEquals(25, top.height());
        assertEquals(75, top.trackRange());

        VerticalScrollbar.Thumb bottom = VerticalScrollbar.computeThumb(10, 100, 300, 16, 999);
        assertEquals(85, bottom.y());
        assertEquals(25, bottom.height());

        VerticalScrollbar.Thumb mid = VerticalScrollbar.computeThumb(10, 100, 300, 16, 150);
        assertEquals(48, mid.y());

        VerticalScrollbar.Thumb noScroll = VerticalScrollbar.computeThumb(20, 80, 0, 16, 0);
        assertEquals(20, noScroll.y());
        assertEquals(80, noScroll.height());
        assertEquals(0, noScroll.trackRange());

        VerticalScrollbar.Thumb tinyTrack = VerticalScrollbar.computeThumb(5, 10, 100, 20, 50);
        assertEquals(10, tinyTrack.height());
        assertEquals(0, tinyTrack.trackRange());
        assertEquals(5, tinyTrack.y());

        VerticalScrollbar.Thumb hugeContent = VerticalScrollbar.computeThumb(0, 200, Integer.MAX_VALUE - 200, 16, 0);
        assertEquals(16, hugeContent.height());
        assertEquals(184, hugeContent.trackRange());
        assertEquals(0, hugeContent.y());
    }

    @Test
    void grabbingInsideThumbDoesNotJumpAndDragsSmoothlyUpAndDown() {
        VerticalScrollbar scrollbar = new VerticalScrollbar();
        // trackTop=10, trackH=100, maxScroll=300 => thumbH=25, trackRange=75
        // At scrollOffset=120 => thumbY = 10 + round(120 * 75 / 300) = 40..65
        int start = scrollbar.beginDrag(55.0, 10, 100, 300, 16, 120);
        assertTrue(scrollbar.isDragging());
        assertEquals(120, start);

        // Moving down 15px moves thumbY from 40 to 55 => ratio 45/75 = 0.6 => 180
        assertEquals(180, scrollbar.dragTo(70.0, 10, 100, 300, 16));
        // Moving back up 45px moves thumbY to 10 => ratio 0 => 0
        assertEquals(0, scrollbar.dragTo(25.0, 10, 100, 300, 16));
        // Overshooting above top clamps to 0
        assertEquals(0, scrollbar.dragTo(-200.0, 10, 100, 300, 16));
        // Overshooting below bottom clamps to maxScroll
        assertEquals(300, scrollbar.dragTo(500.0, 10, 100, 300, 16));

        assertTrue(scrollbar.endDrag());
        assertFalse(scrollbar.isDragging());
        assertFalse(scrollbar.endDrag());
    }

    @Test
    void clickingTrackOutsideThumbCentersThumbOnCursor() {
        VerticalScrollbar scrollbar = new VerticalScrollbar();
        // trackTop=0, trackH=100, maxScroll=300 => thumbH=25, trackRange=75; thumb starts at 0..25
        // Clicking at y=50 centers thumb at 37.5..62.5 => ratio 37.5/75 = 0.5 => scroll=150
        int jumped = scrollbar.beginDrag(50.0, 0, 100, 300, 16, 0);
        assertTrue(scrollbar.isDragging());
        assertEquals(150, jumped);

        // Clicking near very bottom clamps to maxScroll
        assertEquals(300, scrollbar.dragTo(99.0, 0, 100, 300, 16));
        assertTrue(scrollbar.endDrag());
    }

    @Test
    void beginDragWithZeroMaxScrollDoesNotEnterDragState() {
        VerticalScrollbar scrollbar = new VerticalScrollbar();
        assertEquals(0, scrollbar.beginDrag(20.0, 0, 100, 0, 16, 10));
        assertFalse(scrollbar.isDragging());
    }

    @Test
    void hitboxIncludesEdgesAndExcludesOutside() {
        assertTrue(VerticalScrollbar.isInHitbox(100, 10, 100, 108, 10, 90));
        assertTrue(VerticalScrollbar.isInHitbox(108, 90, 100, 108, 10, 90));
        assertFalse(VerticalScrollbar.isInHitbox(99.9, 50, 100, 108, 10, 90));
        assertFalse(VerticalScrollbar.isInHitbox(109, 50, 100, 108, 10, 90));
        assertFalse(VerticalScrollbar.isInHitbox(104, 9.5, 100, 108, 10, 90));
        assertFalse(VerticalScrollbar.isInHitbox(104, 90.5, 100, 108, 10, 90));
    }
}

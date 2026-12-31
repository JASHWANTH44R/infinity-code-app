package com.infinitycode.ui.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InfinityMotionTest {

    @Test
    fun tabSlideDirectionReflectsNavigationOrder() {
        assertEquals(1, InfinityMotion.tabSlideDirection(fromIndex = 0, toIndex = 2))
        assertEquals(-1, InfinityMotion.tabSlideDirection(fromIndex = 3, toIndex = 1))
        assertEquals(0, InfinityMotion.tabSlideDirection(fromIndex = 1, toIndex = 1))
    }

    @Test
    fun stackRecedeTokensStayWithinNaturalBounds() {
        assertTrue(InfinityMotion.RECEDE_SCALE in 0.85f..0.99f)
        assertTrue(InfinityMotion.RECEDE_ALPHA in 0.4f..0.95f)
        assertTrue(InfinityMotion.RECEDE_OFFSET_FRACTION in 0.02f..0.25f)
        assertTrue(InfinityMotion.PUSH_DURATION_MS >= InfinityMotion.POP_DURATION_MS)
        assertTrue(InfinityMotion.TAB_PILL_STIFFNESS > 0f)
        assertTrue(InfinityMotion.TAB_PILL_DAMPING in 0.5f..1.0f)
        assertTrue(InfinityMotion.SKELETON_HANDOFF_MS > 0)
        assertTrue(InfinityMotion.SHIMMER_CYCLE_MS > 0)
    }
}

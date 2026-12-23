package com.biliwave.android.ui

import com.biliwave.android.core.DiscoverItem
import com.biliwave.android.ui.components.SwipeMath
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeAndDiscoverTest {
    @Test
    fun horizontalLockRequiresSlopAndDirection() {
        assertFalse(SwipeMath.rowHorizontal(15f, 0f, 10f))
        assertFalse(SwipeMath.rowHorizontal(17f, -10f, 10f))
        assertTrue(SwipeMath.rowHorizontal(-18f, 10f, 10f))
        assertFalse(SwipeMath.playerHorizontal(-15f, 10f))
        assertTrue(SwipeMath.playerHorizontal(16f, -10f))
    }

    @Test
    fun rowActionsRequireFinalDisplacementInEitherDirection() {
        assertEquals(96f, SwipeMath.rowThreshold(200, 1f, false), 0f)
        assertEquals(112f, SwipeMath.rowThreshold(200, 1f, true), 0f)
        for (destructive in listOf(false, true)) {
            val threshold = SwipeMath.rowThreshold(1080, 2.625f, destructive)
            assertEquals(if (destructive) 432f else 367.2f, threshold, 0.001f)
            assertEquals(-150f, SwipeMath.resistedOffset(-150f, threshold), 0f)
            assertTrue(SwipeMath.resistedOffset(10000f, threshold) < threshold * 1.34f)
            assertFalse(SwipeMath.reached(-150f, threshold))
            assertTrue(SwipeMath.reached(threshold, threshold))
            assertTrue(SwipeMath.reached(-threshold, threshold))
            assertFalse(SwipeMath.reached(threshold - 1f, threshold))
        }
    }

    @Test
    fun coverTriggerIsReachableAtAllDisplayDensities() {
        for (dpi in listOf(160, 320, 420, 480, 640)) {
            val density = dpi / 160f
            val threshold = SwipeMath.coverThreshold.value * density
            val limit = SwipeMath.coverLimit.value * density
            assertEquals(68f * density, threshold, 0f)
            assertEquals(108f * density, limit, 0f)
            assertTrue(limit > threshold)
            assertFalse(SwipeMath.reached(-threshold + 1f, threshold))
            assertTrue(SwipeMath.reached(-threshold, threshold))
            assertTrue(SwipeMath.reached(limit, threshold))
            assertFalse(SwipeMath.reached(70f * density, SwipeMath.miniThreshold.value * density))
        }
    }

    @Test
    fun onlyAnEmptyNextPageWrapsToTheFirstPage() = runTest {
        val requests = mutableListOf<Int>()
        val current = listOf(DiscoverItem("BV1", 1, "A", "UP"))
        val next = BiliWaveViewModel.loadDiscoverBatch(3) { page ->
            requests.add(page)
            current
        }
        assertEquals(listOf(3), requests)
        assertEquals(3 to current, next)
        assertFalse(BiliWaveViewModel.hasNewRecommendations(current, next.second))

        requests.clear()
        val wrapped = BiliWaveViewModel.loadDiscoverBatch(4) { page ->
            requests.add(page)
            if (page == 1) current else emptyList()
        }
        assertEquals(listOf(4, 1), requests)
        assertEquals(1 to current, wrapped)
        assertFalse(BiliWaveViewModel.hasNewRecommendations(current, wrapped.second))
    }

    @Test
    fun recommendationIdentityIgnoresOrderingAndMetadataButIncludesPart() {
        val first = DiscoverItem("BV1", 1, "A", "UP")
        val second = first.copy(bvid = "BV2")
        val current = listOf(first, second)
        assertFalse(BiliWaveViewModel.hasNewRecommendations(current, current))
        assertFalse(BiliWaveViewModel.hasNewRecommendations(current, emptyList()))
        assertFalse(BiliWaveViewModel.hasNewRecommendations(current, listOf(second, first.copy(playCount = 3))))
        assertFalse(BiliWaveViewModel.hasNewRecommendations(current, listOf(first)))
        assertTrue(BiliWaveViewModel.hasNewRecommendations(current, listOf(first, first.copy(cid = 2))))
    }
}

package com.gesturemap.spatial.gesture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkerLocatorTest {

    private val t0 = 1_000_000_000L

    @Test
    fun thumbAndIndexSetPositionAndYawAlongMinusZ() {
        val locator = MarkerLocator()
        locator.start(t0)
        val thumb = Vec3(0f, 1f, 0f)
        val index = Vec3(0f, 1f, -0.1f) // 前方 -Z 方向 → yaw 0
        val r = locator.update(thumb, index, null, t0 + 100_000_000L)
        assertTrue(r.active)
        assertEquals(thumb, r.position)
        assertEquals(0f, r.yawDeg!!, 0.01f)
        assertEquals(10, r.remainingSec)
    }

    @Test
    fun horizontalRightIndexGivesYawMinus90AndQuatMapsMinusZToDirection() {
        val locator = MarkerLocator()
        locator.start(t0)
        val thumb = Vec3(0f, 1f, 0f)
        val index = Vec3(0.1f, 1.5f, 0f) // +X 方向（Y 被压平）→ 局部 -Z 指向 +X → yaw -90°
        val r = locator.update(thumb, index, null, t0 + 1_000_000_000L)
        assertEquals(-90f, r.yawDeg!!, 0.01f)
        val q = quatFromEulerUnity(0f, r.yawDeg!!, 0f)
        val fwd = rotate(q, Vec3(0f, 0f, -1f))
        assertEquals(1f, fwd.x, 0.001f)
        assertEquals(0f, fwd.y, 0.001f)
        assertEquals(0f, fwd.z, 0.001f)
    }

    @Test
    fun yawRotatesMinusZToThumbIndexDirection() {
        val locator = MarkerLocator()
        locator.start(t0)
        val thumb = Vec3(0f, 1f, 0f)
        val index = Vec3(-0.1f, 1.3f, -0.1f) // 左前方 → yaw 45°
        val r = locator.update(thumb, index, null, t0 + 100_000_000L)
        assertEquals(45f, r.yawDeg!!, 0.01f)
        val q = quatFromEulerUnity(0f, r.yawDeg!!, 0f)
        val fwd = rotate(q, Vec3(0f, 0f, -1f))
        assertEquals(-0.7071f, fwd.x, 0.001f)
        assertEquals(0f, fwd.y, 0.001f)
        assertEquals(-0.7071f, fwd.z, 0.001f)
    }

    @Test
    fun leftIndexNearRightThumbConfirmsAndStops() {
        val locator = MarkerLocator()
        locator.start(t0)
        val thumb = Vec3(0f, 1f, 0f)
        val index = Vec3(0f, 1f, 0.1f)
        val r = locator.update(thumb, index, Vec3(0.01f, 1.01f, 0.01f), t0 + 500_000_000L)
        assertTrue(r.confirmed)
        assertFalse(r.active)
        assertFalse(locator.active)
        assertNull(locator.update(thumb, index, null, t0 + 600_000_000L).position)
    }

    @Test
    fun leftIndexFarDoesNotConfirm() {
        val locator = MarkerLocator()
        locator.start(t0)
        val r = locator.update(Vec3(0f, 1f, 0f), Vec3(0f, 1f, 0.1f), Vec3(0.2f, 1f, 0f), t0 + 100_000_000L)
        assertFalse(r.confirmed)
        assertTrue(r.active)
    }

    @Test
    fun timeoutAfterTenSeconds() {
        val locator = MarkerLocator()
        locator.start(t0)
        val r = locator.update(null, null, null, t0 + 10_000_000_001L)
        assertTrue(r.timedOut)
        assertFalse(r.active)
        assertFalse(locator.active)
    }

    @Test
    fun shortDirectionKeepsLastValidYaw() {
        val locator = MarkerLocator()
        locator.start(t0)
        val thumb = Vec3(0f, 1f, 0f)
        locator.update(thumb, Vec3(0f, 1f, -0.1f), null, t0 + 100_000_000L) // yaw 0
        // 食指几乎贴回拇指：方向长度 < 1cm，沿用上次 yaw
        val r = locator.update(thumb, Vec3(0.002f, 1f, -0.003f), null, t0 + 200_000_000L)
        assertEquals(thumb, r.position)
        assertEquals(0f, r.yawDeg!!, 0.01f)
    }

    @Test
    fun leftIndexCannotConfirmBeforeAnyValidDirection() {
        val locator = MarkerLocator()
        locator.start(t0)
        val r = locator.update(Vec3(0f, 1f, 0f), null, Vec3(0.01f, 1f, 0f), t0 + 100_000_000L)
        assertFalse(r.confirmed)
        assertTrue(r.active)
        assertNull(r.position)
    }

    @Test
    fun missingRightIndexKeepsUsingLastYawAndLatestThumbPosition() {
        val locator = MarkerLocator()
        locator.start(t0)
        locator.update(Vec3(0f, 1f, 0f), Vec3(0f, 1f, -0.1f), null, t0 + 100_000_000L)
        val movedThumb = Vec3(0.2f, 1f, 0.3f)
        val r = locator.update(movedThumb, null, null, t0 + 200_000_000L)
        assertEquals(movedThumb, r.position)
        assertEquals(0f, r.yawDeg!!, 0.01f)
    }
}

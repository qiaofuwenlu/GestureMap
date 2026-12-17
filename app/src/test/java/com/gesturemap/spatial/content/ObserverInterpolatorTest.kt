package com.gesturemap.spatial.content

import com.gesturemap.spatial.gesture.Quat4
import com.gesturemap.spatial.gesture.quatAxisAngle
import com.gesturemap.spatial.gesture.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObserverInterpolatorTest {

    private fun snapshot(
        x: Float = 0f,
        y: Float = 0.92f,
        z: Float = -0.95f,
        rot: Quat4 = Quat4(0f, 0f, 0f, 1f),
        zoom: Float = 1f
    ) = MapSnapshot(
        basePosX = x, basePosY = y, basePosZ = z,
        baseRotX = rot.x, baseRotY = rot.y, baseRotZ = rot.z, baseRotW = rot.w,
        zoom = zoom, contentYawDeg = 0f, panX = 0f, panZ = 0f,
        posX = 0f, posY = 0f, posDepth = 0f, mapScale = 1f, range01 = 1f,
        rotXDeg = 0f, rotYDeg = 0f, rotZDeg = 0f,
        followHead = false, circle = false,
        renderStyle = RenderStyle.CLASSIC, city = CityOption.LUJIAZUI,
        region = RegionOption.ALL
    )

    private fun dot(a: Quat4, b: Quat4): Float =
        a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w

    @Test
    fun stepBeforePushReturnsNull() {
        val interp = ObserverInterpolator()
        assertNull(interp.step(1f / 60f))
        interp.push(snapshot())
        assertNotNull(interp.step(1f / 60f))
    }

    @Test
    fun smoothsTowardTargetAndConverges() {
        val interp = ObserverInterpolator(smoothRate = 18f)
        interp.push(snapshot(x = 0f))
        val first = interp.step(1f / 60f)!!
        assertEquals(0f, first.basePosX, 1e-5f)

        interp.push(snapshot(x = 1f))
        val mid = interp.step(1f / 60f)!!
        assertTrue("should move partway, got ${mid.basePosX}", mid.basePosX > 0f && mid.basePosX < 1f)
        var last = mid
        repeat(120) { last = interp.step(1f / 60f)!! }
        assertEquals(1f, last.basePosX, 0.01f)
        assertEquals(0.92f, last.basePosY, 1e-4f)
        assertEquals(-0.95f, last.basePosZ, 1e-4f)
    }

    @Test
    fun largeJumpSnapsImmediately() {
        val interp = ObserverInterpolator(snapDistanceM = 4f)
        interp.push(snapshot(x = 0f))
        interp.step(1f / 60f)
        interp.push(snapshot(x = 12f))
        val after = interp.step(1f / 60f)!!
        assertEquals(12f, after.basePosX, 1e-5f)
    }

    @Test
    fun nonBaseFieldsUseLatestSnapshotImmediately() {
        val interp = ObserverInterpolator()
        interp.push(snapshot(x = 0f, zoom = 1f))
        interp.step(1f / 60f)
        interp.push(snapshot(x = 1f, zoom = 2.5f))
        val s = interp.step(1f / 60f)!!
        // basePos 在插值中，但 zoom 必须立即是新值
        assertTrue(s.basePosX > 0f && s.basePosX < 1f)
        assertEquals(2.5f, s.zoom, 0f)
    }

    @Test
    fun rotationInterpolatesAlongShortestArc() {
        val target = quatAxisAngle(Vec3(0f, 1f, 0f), 90f)
        val a = ObserverInterpolator()
        a.push(snapshot(rot = Quat4(0f, 0f, 0f, 1f)))
        a.step(1f / 60f)
        a.push(snapshot(rot = target))
        val mid = a.step(1f / 60f)!!
        // 最短路径：中间四元数与目标同号（dot > 0）
        val midQ = Quat4(mid.baseRotX, mid.baseRotY, mid.baseRotZ, mid.baseRotW)
        assertTrue("expect shortest arc, dot=${dot(midQ, target)}", dot(midQ, target) > 0f)
        var last = mid
        repeat(120) { last = a.step(1f / 60f)!! }
        val endQ = Quat4(last.baseRotX, last.baseRotY, last.baseRotZ, last.baseRotW)
        assertEquals(1f, kotlin.math.abs(dot(endQ, target)), 0.005f)

        // 目标取反（-target）应走同一最短弧，而不是绕远路
        val b = ObserverInterpolator()
        b.push(snapshot(rot = Quat4(0f, 0f, 0f, 1f)))
        b.step(1f / 60f)
        b.push(snapshot(rot = Quat4(-target.x, -target.y, -target.z, -target.w)))
        val midB = b.step(1f / 60f)!!
        val midBQ = Quat4(midB.baseRotX, midB.baseRotY, midB.baseRotZ, midB.baseRotW)
        assertEquals(midQ.y, midBQ.y, 1e-3f)
        assertEquals(midQ.w, midBQ.w, 1e-3f)
    }

    @Test
    fun resetClearsState() {
        val interp = ObserverInterpolator()
        interp.push(snapshot())
        interp.step(1f / 60f)
        interp.reset()
        assertNull(interp.step(1f / 60f))
    }
}

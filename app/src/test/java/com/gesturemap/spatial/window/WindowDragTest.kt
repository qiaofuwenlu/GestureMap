package com.gesturemap.spatial.window

import com.gesturemap.spatial.gesture.Quat4
import com.gesturemap.spatial.gesture.Vec3
import com.gesturemap.spatial.gesture.slot.SlotPanelPose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowDragTest {
    private val identity = Quat4(0f, 0f, 0f, 1f)
    private val head = Vec3(0f, 1.6f, 0f)

    private fun poseAt(x: Float, y: Float, z: Float) = SlotPanelPose(
        Vec3(x, y, z), identity, Vec3(0f, 0f, -1f), Vec3(1f, 0f, 0f), Vec3(0f, 1f, 0f)
    )

    @Test
    fun openStaysFixedWhenNotDragged() {
        val c = WindowDragController(0.454f, 0.358f)
        val p = poseAt(0f, 1.42f, -0.49f)
        c.open(p)
        assertFalse(c.dragging)
        val after = c.step(head, identity)!!
        assertEquals(p.position.x, after.position.x, 0f)
        assertEquals(p.position.y, after.position.y, 0f)
        assertEquals(p.position.z, after.position.z, 0f)
    }

    @Test
    fun dragMovesTowardTargetInBoundedStepsAndStops() {
        val c = WindowDragController(0.454f, 0.358f)
        c.open(poseAt(0f, 1.42f, -0.49f))
        c.onDragStart()
        assertTrue(c.dragging)
        c.onDrag(0.2f, -0.1f)
        val targetX = 0.454f * 0.2f
        val targetY = 1.42f + 0.358f * 0.1f
        var last = c.pose!!.position
        var steps = 0
        while (steps < 60) {
            val p = c.step(head, identity)!!
            val stepLen = (p.position - last).length()
            assertTrue("step len $stepLen must be <= 0.012", stepLen <= 0.0121f)
            last = p.position
            steps++
            if ((p.position - Vec3(targetX, targetY, -0.49f)).length() < 0.001f) break
        }
        assertEquals(targetX, last.x, 0.001f)
        assertEquals(targetY, last.y, 0.001f)
        assertTrue("should converge in bounded steps, got $steps", steps < 60)
    }

    @Test
    fun dragOffsetsAreClampedAndWildEventsDropped() {
        val c = WindowDragController(0.454f, 0.358f, maxPlanarX = 0.40f, maxPlanarY = 0.22f)
        c.open(poseAt(0f, 1.42f, -0.49f))
        c.onDragStart()
        c.onDrag(0.6f, -0.6f)
        repeat(80) { c.step(head, identity) }
        val p = c.pose!!.position
        assertEquals(0.454f * 0.6f, p.x, 0.002f)
        assertEquals(1.42f + 0.358f * 0.6f, p.y, 0.002f)

        val c2 = WindowDragController(0.454f, 0.358f)
        c2.open(poseAt(0f, 1.42f, -0.49f))
        c2.onDragStart()
        c2.onDrag(5f, 0f)
        assertEquals(1, c2.droppedEvents)
        repeat(10) { c2.step(head, identity) }
        assertEquals(0f, c2.pose!!.position.x, 1e-5f)
    }

    @Test
    fun newDragSessionStartsFromCurrentTargetWithoutJumpingBack() {
        val c = WindowDragController(0.454f, 0.358f)
        c.open(poseAt(0f, 1.42f, -0.49f))
        c.onDragStart()
        c.onDrag(0.1f, 0f)
        repeat(40) { c.step(head, identity) }
        val reached = c.pose!!.position.x
        c.onDragEnd()
        assertFalse(c.dragging)
        c.onDragStart()
        c.onDrag(0f, 0f)
        repeat(10) { c.step(head, identity) }
        assertEquals(reached, c.pose!!.position.x, 0.001f)
    }
}

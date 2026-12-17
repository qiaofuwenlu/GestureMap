package com.gesturemap.spatial.content

import com.gesturemap.spatial.gesture.slot.SlotProperty
import org.junit.Assert.assertEquals
import org.junit.Test

class SlotFormatTest {

    @Test
    fun mapRangeFormatAcceptsFloatValue() {
        val state = MapState()
        val range = state.rangeOf(SlotProperty.MAP_RANGE)
        val label = SlotPropertyUi.format(SlotProperty.MAP_RANGE, 0.5f, range)
        assertEquals("50%", label)
    }

    @Test
    fun joystickHudDoesNotShowBogusDegreeValue() {
        val state = MapState()
        val label = SlotPropertyUi.format(SlotProperty.MAP_JOYSTICK, 0f, state.rangeOf(SlotProperty.MAP_JOYSTICK))
        assertEquals("", label)
    }
}

package com.gesturemap.spatial.net

import com.gesturemap.spatial.content.CityOption
import com.gesturemap.spatial.content.MapSnapshot
import com.gesturemap.spatial.content.RegionOption
import com.gesturemap.spatial.content.RenderStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer

class LanCoopProtocolTest {

    private val sample = MapSnapshot(
        basePosX = 0.1f, basePosY = 0.92f, basePosZ = -0.95f,
        baseRotX = 0.01f, baseRotY = 0.02f, baseRotZ = 0.03f, baseRotW = 0.999f,
        zoom = 1.5f, contentYawDeg = -30f,
        panX = 120.5f, panZ = -88.25f,
        posX = 0.05f, posY = -0.03f, posDepth = 0.11f,
        mapScale = 1.2f, range01 = 0.75f,
        rotXDeg = 10f, rotYDeg = -20f, rotZDeg = 5f,
        followHead = true, circle = true,
        renderStyle = RenderStyle.WIREFRAME,
        city = CityOption.ZHUJIANG,
        region = RegionOption.CANTON_TOWER
    )

    @Test
    fun emptyPacketsRoundTripForAllTypes() {
        for (type in CoopPacketType.entries) {
            val bytes = LanCoopProtocol.encodeEmpty(type)
            val parsed = LanCoopProtocol.parse(bytes, bytes.size)
            assertNotNull(parsed)
            assertEquals(type, parsed!!.type)
            assertEquals(0, parsed.payload.size)
        }
    }

    @Test
    fun statePacketRoundTripKeepsAllFields() {
        val bytes = LanCoopProtocol.encodeState(42, sample)
        assertEquals(LanCoopProtocol.HEADER_SIZE + LanCoopProtocol.STATE_PAYLOAD_SIZE, bytes.size)
        val parsed = LanCoopProtocol.parse(bytes, bytes.size)
        assertNotNull(parsed)
        assertEquals(CoopPacketType.STATE, parsed!!.type)
        val st = LanCoopProtocol.decodeState(parsed.payload)
        assertNotNull(st)
        assertEquals(42, st!!.seq)
        assertEquals(sample, st.snapshot)
    }

    @Test
    fun rejectsBadMagicVersionTypeAndLength() {
        val good = LanCoopProtocol.encodeEmpty(CoopPacketType.DISCOVER)
        val badMagic = good.copyOf().also { it[0] = 0 }
        assertNull(LanCoopProtocol.parse(badMagic, badMagic.size))
        val badVersion = good.copyOf().also { it[4] = 99 }
        assertNull(LanCoopProtocol.parse(badVersion, badVersion.size))
        val badType = good.copyOf().also { it[5] = 127 }
        assertNull(LanCoopProtocol.parse(badType, badType.size))
        assertNull(LanCoopProtocol.parse(good, 3))
        assertNull(LanCoopProtocol.parse(ByteArray(600) { 'G'.code.toByte() }, 600))
    }

    @Test
    fun rejectsShortInvalidEnumAndNonFiniteStatePayload() {
        val good = LanCoopProtocol.encodeState(1, sample)
        val payload = good.copyOfRange(LanCoopProtocol.HEADER_SIZE, good.size)

        assertNull(LanCoopProtocol.decodeState(payload.copyOf(payload.size - 1)))

        // 最后一个字节是 region ordinal：改成越界值
        val badEnum = payload.copyOf().also { it[it.size - 1] = 99 }
        assertNull(LanCoopProtocol.decodeState(badEnum))

        // 把第一个 float（basePosX）改成 NaN
        val nan = payload.copyOf()
        ByteBuffer.wrap(nan).putFloat(4, Float.NaN)
        assertNull(LanCoopProtocol.decodeState(nan))
    }
}

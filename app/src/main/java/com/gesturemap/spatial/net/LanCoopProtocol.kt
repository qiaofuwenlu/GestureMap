package com.gesturemap.spatial.net

import com.gesturemap.spatial.content.CityOption
import com.gesturemap.spatial.content.MapSnapshot
import com.gesturemap.spatial.content.RegionOption
import com.gesturemap.spatial.content.RenderStyle
import java.nio.ByteBuffer

/** 联机协议包类型（局域网 UDP，二进制）。 */
enum class CoopPacketType(val code: Int) {
    DISCOVER(1),
    HOST_HERE(2),
    JOIN(3),
    WELCOME(4),
    STATE(5),
    HEARTBEAT(6),
    LEAVE(7),
    BYE(8),
    /** 主机拒绝加入：观察者人数已达上限（2026-12-17 新增；旧版客户端忽略未知类型）。 */
    BUSY(9);

    companion object {
        fun fromCode(code: Int): CoopPacketType? = entries.firstOrNull { it.code == code }
    }
}

data class CoopPacket(val type: CoopPacketType, val payload: ByteArray)

data class CoopStatePacket(val seq: Int, val snapshot: MapSnapshot)

/**
 * GestureMap 联机协议（Kotlin 原生 UDP，参考工程用 UDP 广播发现 + 周期状态同步的思路，
 * 但去掉 LiteNetLib/房间/账号等重层，按本需求简化为「主机 → 观察者」单向状态流）。
 *
 * 包头：magic(4B "GMP1") + version(1B) + type(1B)，全部大端。
 * - 除 STATE 外其余包无载荷；
 * - STATE：seq(4B) + MapSnapshot 固定 80B（19 个 float + flags 1B + 3 个枚举 ordinal 1B）。
 */
object LanCoopProtocol {
    const val MAGIC = 0x474D5031 // ASCII "GMP1"
    const val VERSION = 1
    const val DEFAULT_PORT = 6650
    const val MAX_PACKET_BYTES = 512
    const val HEADER_SIZE = 6

    /** seq(4) + 19 floats(76) + flags(1) + 3 enum ordinals(3)。 */
    const val STATE_PAYLOAD_SIZE = 4 + 19 * 4 + 1 + 3

    private const val FLAG_FOLLOW = 1
    private const val FLAG_CIRCLE = 2

    fun encodeEmpty(type: CoopPacketType): ByteArray {
        val bb = ByteBuffer.allocate(HEADER_SIZE)
        writeHeader(bb, type)
        return bb.array()
    }

    fun encodeState(seq: Int, snapshot: MapSnapshot): ByteArray {
        val bb = ByteBuffer.allocate(HEADER_SIZE + STATE_PAYLOAD_SIZE)
        writeHeader(bb, CoopPacketType.STATE)
        bb.putInt(seq)
        bb.putFloat(snapshot.basePosX)
        bb.putFloat(snapshot.basePosY)
        bb.putFloat(snapshot.basePosZ)
        bb.putFloat(snapshot.baseRotX)
        bb.putFloat(snapshot.baseRotY)
        bb.putFloat(snapshot.baseRotZ)
        bb.putFloat(snapshot.baseRotW)
        bb.putFloat(snapshot.zoom)
        bb.putFloat(snapshot.contentYawDeg)
        bb.putFloat(snapshot.panX)
        bb.putFloat(snapshot.panZ)
        bb.putFloat(snapshot.posX)
        bb.putFloat(snapshot.posY)
        bb.putFloat(snapshot.posDepth)
        bb.putFloat(snapshot.mapScale)
        bb.putFloat(snapshot.range01)
        bb.putFloat(snapshot.rotXDeg)
        bb.putFloat(snapshot.rotYDeg)
        bb.putFloat(snapshot.rotZDeg)
        var flags = 0
        if (snapshot.followHead) flags = flags or FLAG_FOLLOW
        if (snapshot.circle) flags = flags or FLAG_CIRCLE
        bb.put(flags.toByte())
        bb.put(snapshot.renderStyle.ordinal.toByte())
        bb.put(snapshot.city.ordinal.toByte())
        bb.put(snapshot.region.ordinal.toByte())
        return bb.array()
    }

    /** 解析数据报；magic/version/type/长度任一非法返回 null（调用方丢弃）。 */
    fun parse(data: ByteArray, length: Int): CoopPacket? {
        if (length < HEADER_SIZE || length > MAX_PACKET_BYTES || length > data.size) return null
        val bb = ByteBuffer.wrap(data, 0, length)
        if (bb.int != MAGIC) return null
        val version = bb.get().toInt() and 0xFF
        if (version != VERSION) return null
        val code = bb.get().toInt() and 0xFF
        val type = CoopPacketType.fromCode(code) ?: return null
        val payload = ByteArray(bb.remaining())
        bb.get(payload)
        return CoopPacket(type, payload)
    }

    /** 解析 STATE 载荷；长度不足、字段非有限值或枚举越界返回 null。 */
    fun decodeState(payload: ByteArray): CoopStatePacket? {
        if (payload.size < STATE_PAYLOAD_SIZE) return null
        val bb = ByteBuffer.wrap(payload, 0, STATE_PAYLOAD_SIZE)
        val seq = bb.int
        val floats = FloatArray(19)
        for (i in floats.indices) {
            val v = bb.float
            if (!v.isFinite()) return null
            floats[i] = v
        }
        val flags = bb.get().toInt() and 0xFF
        val renderStyle = RenderStyle.entries.getOrNull(bb.get().toInt() and 0xFF)
            ?: return null
        val city = CityOption.entries.getOrNull(bb.get().toInt() and 0xFF)
            ?: return null
        val region = RegionOption.entries.getOrNull(bb.get().toInt() and 0xFF)
            ?: return null
        val snapshot = MapSnapshot(
            basePosX = floats[0],
            basePosY = floats[1],
            basePosZ = floats[2],
            baseRotX = floats[3],
            baseRotY = floats[4],
            baseRotZ = floats[5],
            baseRotW = floats[6],
            zoom = floats[7],
            contentYawDeg = floats[8],
            panX = floats[9],
            panZ = floats[10],
            posX = floats[11],
            posY = floats[12],
            posDepth = floats[13],
            mapScale = floats[14],
            range01 = floats[15],
            rotXDeg = floats[16],
            rotYDeg = floats[17],
            rotZDeg = floats[18],
            followHead = (flags and FLAG_FOLLOW) != 0,
            circle = (flags and FLAG_CIRCLE) != 0,
            renderStyle = renderStyle,
            city = city,
            region = region
        )
        return CoopStatePacket(seq, snapshot)
    }

    private fun writeHeader(bb: ByteBuffer, type: CoopPacketType) {
        bb.putInt(MAGIC)
        bb.put(VERSION.toByte())
        bb.put(type.code.toByte())
    }
}

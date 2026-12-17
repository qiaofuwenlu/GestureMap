package com.gesturemap.spatial.net

import com.gesturemap.spatial.content.CityOption
import com.gesturemap.spatial.content.RegionOption
import com.gesturemap.spatial.content.RenderStyle
import com.gesturemap.spatial.content.MapState
import com.gesturemap.spatial.content.captureSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * 本机 UDP 回环联调：主机 127.0.0.1 路径绕过 255.255.255.255 广播（测试注入 directDiscoverTargets），
 * 验证发现→加入→首包状态→状态变化推送→退出→主机停止通知观察者。
 */
class LanCoopSessionLoopbackTest {

    private fun freeUdpPort(): Int = ServerSocket(0).use { it.localPort }

    private fun waitUntil(timeoutMs: Long = 4000, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return
            Thread.sleep(20)
        }
        assertTrue("waitUntil timeout", cond())
    }

    private fun snapshot(zoom: Float) = MapState().apply {
        this.zoom = zoom
        contentYawDeg = zoom * 10f
        followHead = zoom > 1.5f
        circle = zoom > 1.8f
        renderStyle = RenderStyle.NIGHT
        city = CityOption.LUJIAZUI
        region = RegionOption.ALL
    }.captureSnapshot()

    @Test
    fun hostObserverJoinStateSyncExitAndBye() {
        val port = freeUdpPort()
        val host = LanCoopSession(port = port, mainPost = { it() })
        val observer = LanCoopSession(
            port = port,
            mainPost = { it() },
            directDiscoverTargets = listOf(InetSocketAddress("127.0.0.1", port))
        )
        try {
            val snapA = snapshot(1.0f)
            host.startHost(snapA)
            waitUntil { host.role == NetRole.HOST }
            Thread.sleep(80) // 等主机 socket 完成 bind

            observer.searchAndJoin()
            waitUntil { observer.role == NetRole.OBSERVER }
            waitUntil { host.observerCount == 1 }

            var remoteA = observer.consumeRemoteSnapshot()
            waitUntil { remoteA != null }
            assertEquals(snapA, remoteA)

            // 主机修改状态 → 观察者收到新快照
            val snapB = snapshot(2.0f)
            host.publishLocalSnapshot(snapB)
            var remoteB: com.gesturemap.spatial.content.MapSnapshot? = null
            waitUntil {
                val s = observer.consumeRemoteSnapshot()
                if (s != null) remoteB = s
                s != null
            }
            assertEquals(snapB, remoteB)

            // 观察者主动退出 → 主机观察者数归零，观察者恢复 IDLE（可编辑）
            observer.exit()
            waitUntil { observer.role == NetRole.IDLE }
            waitUntil { host.observerCount == 0 }

            // 再让一个新观察者加入，然后主机退出 → 观察者收到 BYE 自动回 IDLE
            val observer2 = LanCoopSession(
                port = port,
                mainPost = { it() },
                directDiscoverTargets = listOf(InetSocketAddress("127.0.0.1", port))
            )
            try {
                observer2.searchAndJoin()
                waitUntil { observer2.role == NetRole.OBSERVER }
                waitUntil { observer2.consumeRemoteSnapshot() != null }
                host.exit()
                waitUntil { observer2.role == NetRole.IDLE }
                assertTrue(observer2.statusText.contains("主机已退出"))
            } finally {
                observer2.close()
            }
        } finally {
            host.close()
            observer.close()
        }
    }

    @Test
    fun searchTimesOutWithoutHost() {
        val port = freeUdpPort()
        val observer = LanCoopSession(
            port = port,
            mainPost = { it() },
            directDiscoverTargets = listOf(InetSocketAddress("127.0.0.1", port))
        )
        try {
            observer.searchAndJoin()
            waitUntil(timeoutMs = 9000) { observer.role == NetRole.IDLE }
            assertTrue(observer.statusText.contains("未搜索到主机"))
        } finally {
            observer.close()
        }
    }

    @Test
    fun snapshotReadOnlyGuardAndConsumeOnlyNewerSeq() {
        val state = MapState()
        state.readOnly = true
        state.apply(com.gesturemap.spatial.gesture.slot.SlotProperty.MAP_ZOOM, 2f)
        assertEquals(1f, state.zoom, 0f)

        val port = freeUdpPort()
        val host = LanCoopSession(port = port, mainPost = { it() })
        val observer = LanCoopSession(
            port = port,
            mainPost = { it() },
            directDiscoverTargets = listOf(InetSocketAddress("127.0.0.1", port))
        )
        try {
            host.startHost(snapshot(1.4f))
            waitUntil { host.role == NetRole.HOST }
            Thread.sleep(80)
            observer.searchAndJoin()
            waitUntil { observer.role == NetRole.OBSERVER }
            var s = observer.consumeRemoteSnapshot()
            waitUntil { s != null }
            assertNotNull(s)
            // 同一 seq 不重复消费
            assertEquals(null, observer.consumeRemoteSnapshot())
        } finally {
            host.close()
            observer.close()
        }
    }

    @Test
    fun hostRejectsExtraObserverWhenFullWithBusy() {
        val port = freeUdpPort()
        val host = LanCoopSession(port = port, mainPost = { it() }, maxObservers = 1)
        val first = LanCoopSession(
            port = port,
            mainPost = { it() },
            directDiscoverTargets = listOf(InetSocketAddress("127.0.0.1", port))
        )
        val second = LanCoopSession(
            port = port,
            mainPost = { it() },
            directDiscoverTargets = listOf(InetSocketAddress("127.0.0.1", port))
        )
        try {
            host.startHost(snapshot(1.0f))
            waitUntil { host.role == NetRole.HOST }
            Thread.sleep(80)
            first.searchAndJoin()
            waitUntil { first.role == NetRole.OBSERVER }
            waitUntil { host.observerCount == 1 }

            second.searchAndJoin()
            waitUntil { second.role == NetRole.IDLE }
            assertTrue("expect full message, got ${second.statusText}", second.statusText.contains("主机人数已满"))
            assertEquals(1, host.observerCount)
            Thread.sleep(250)
            assertEquals(NetRole.OBSERVER, first.role)
        } finally {
            host.close()
            first.close()
            second.close()
        }
    }
}

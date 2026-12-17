package com.gesturemap.spatial.net

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.gesturemap.spatial.content.MapSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

enum class NetRole { IDLE, SEARCHING, HOST, OBSERVER }

/** 单台主机允许同时连接的观察者上限（2026-12-17 遗留项补齐）。 */
const val MAX_COOP_OBSERVERS = 8

/**
 * GestureMap 局域网联机会话（2026-12-17 定案）。
 *
 * 角色模型：
 * - IDLE：单人，可自由编辑地图；
 * - SEARCHING：观察者点击「搜索主机」后的发现/连接过渡态；
 * - HOST：本机开启 UDP 服务端，地图状态为权威源，状态变化即广播给观察者；
 * - OBSERVER：连上主机后只接收 STATE 快照，地图 1:1 应用主机状态（本地只读）。
 *
 * 线程模型：
 * - 所有 socket 收发都在 IO 协程中（[Dispatchers.IO]）；
 * - Compose 状态（role/statusText/observerCount）只通过 [mainPost] 在主线程更新（单测注入同步 post）；
 * - 最新主机快照由页面帧循环每帧写入 [publishLocalSnapshot]（@Volatile），发送协程读取；
 * - 观察者收到的快照写入 [pendingRemote]（@Volatile），页面帧循环在主线程调用
 *   [consumeRemoteSnapshot] 后 `MapState.applySnapshot(...)`。
 *
 * 协议与常量见 [LanCoopProtocol]。
 */
class LanCoopSession(
    private val port: Int = LanCoopProtocol.DEFAULT_PORT,
    private val mainPost: (() -> Unit) -> Unit = ::postToAndroidMain,
    /** 仅供单测：额外直接发送 DISCOVER 的目标地址（正常为空，只走 255.255.255.255 广播）。 */
    private val directDiscoverTargets: List<InetSocketAddress> = emptyList(),
    /** 观察者人数上限（默认 [MAX_COOP_OBSERVERS]，单测可调小）。 */
    private val maxObservers: Int = MAX_COOP_OBSERVERS
) {
    var role by mutableStateOf(NetRole.IDLE)
        private set

    var statusText by mutableStateOf("未联机")
        private set

    var observerCount by mutableStateOf(0)
        private set

    private data class RemoteState(val seq: Int, val snapshot: MapSnapshot)

    private class ObserverEntry(
        val endpoint: InetSocketAddress,
        @Volatile var lastSeenMs: Long
    )

    private val generation = AtomicInteger(0)
    private val scopeLock = Any()
    private var scope: CoroutineScope? = null
    private val sendLock = Any()
    private val observers = ConcurrentHashMap<String, ObserverEntry>()
    private val stateSeq = AtomicInteger(0)

    @Volatile
    private var serverSocket: DatagramSocket? = null

    @Volatile
    private var clientSocket: DatagramSocket? = null

    /** 已交给告别线程收尾的 socket：接收协程的 finally 不再抢先关闭，避免 LEAVE/BYE 发不出去。 */
    private val farewellSockets = ConcurrentHashMap.newKeySet<DatagramSocket>()

    @Volatile
    private var hostEndpoint: InetSocketAddress? = null

    @Volatile
    private var localSnapshot: MapSnapshot? = null

    @Volatile
    private var pendingRemote: RemoteState? = null

    /** 仅在主线程（帧循环）访问。 */
    private var lastAppliedSeq = Int.MIN_VALUE

    /** 页面帧循环每帧调用：发布本机当前地图 3D 状态（仅主机角色会被发送协程使用）。 */
    fun publishLocalSnapshot(snapshot: MapSnapshot) {
        localSnapshot = snapshot
    }

    /** 页面帧循环在主线程调用：取出并消费一条比已应用更新的主机快照。 */
    fun consumeRemoteSnapshot(): MapSnapshot? {
        if (role != NetRole.OBSERVER) return null
        val remote = pendingRemote ?: return null
        if (remote.seq <= lastAppliedSeq) return null
        lastAppliedSeq = remote.seq
        return remote.snapshot
    }

    // ---------------- 对外动作（主线程调用） ----------------

    /** 点击「创建主机」。 */
    fun startHost(initialSnapshot: MapSnapshot) {
        if (role != NetRole.IDLE) return
        localSnapshot = initialSnapshot
        observers.clear()
        stateSeq.set(0)
        val myGen = generation.incrementAndGet()
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        synchronized(scopeLock) { scope = newScope }
        role = NetRole.HOST
        observerCount = 0
        statusText = "主机中 · 等待观察者搜索加入"
        newScope.launch { runHost(myGen) }
    }

    /** 点击「搜索主机」（自动发现 + 加入为主机观察者）。 */
    fun searchAndJoin() {
        if (role != NetRole.IDLE) return
        pendingRemote = null
        lastAppliedSeq = Int.MIN_VALUE
        val myGen = generation.incrementAndGet()
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        synchronized(scopeLock) { scope = newScope }
        role = NetRole.SEARCHING
        observerCount = 0
        statusText = "搜索主机中…（需与主机在同一 Wi-Fi）"
        newScope.launch { runObserver(myGen) }
    }

    /** 点击「退出联机」/ 取消搜索 / 主机停止服务（主线程调用）。 */
    fun exit() {
        when (role) {
            NetRole.HOST -> {
                val sock = serverSocket
                serverSocket = null
                val targets = observers.values.map { it.endpoint }
                observers.clear()
                // 先登记/启动告别线程，再递增代数并取消协程，保证 BYE 不会被 finally 抢先关掉 socket
                if (sock != null) {
                    sendFarewellAndClose(sock, targets, LanCoopProtocol.encodeEmpty(CoopPacketType.BYE))
                }
                generation.incrementAndGet()
                cancelScope()
                resetCommon()
                observerCount = 0
                role = NetRole.IDLE
                statusText = "已退出联机"
            }
            NetRole.OBSERVER -> {
                val sock = clientSocket
                val ep = hostEndpoint
                clientSocket = null
                if (sock != null && ep != null) {
                    sendFarewellAndClose(sock, listOf(ep), LanCoopProtocol.encodeEmpty(CoopPacketType.LEAVE))
                } else if (sock != null) {
                    runCatching { sock.close() }
                }
                stopClientToIdle("已退出联机")
            }
            NetRole.SEARCHING -> stopClientToIdle("已取消搜索主机")
            NetRole.IDLE -> Unit
        }
    }

    /** 页面销毁时调用（等价退出联机 + 释放资源）。 */
    fun close() {
        exit()
    }

    // ---------------- 内部实现 ----------------

    private fun stopClientToIdle(message: String) {
        generation.incrementAndGet()
        val sock = clientSocket
        clientSocket = null
        if (sock != null) closeUnlessHandedOff(sock)
        cancelScope()
        hostEndpoint = null
        resetCommon()
        observerCount = 0
        role = NetRole.IDLE
        statusText = message
    }

    private fun resetCommon() {
        pendingRemote = null
        lastAppliedSeq = Int.MIN_VALUE
    }

    private fun cancelScope() {
        val s = synchronized(scopeLock) {
            val cur = scope
            scope = null
            cur
        }
        s?.cancel()
    }

    private suspend fun runHost(myGen: Int) = coroutineScope {
        val socket = try {
            val bindPort = port // 注意：apply 内 DatagramSocket.port 未连接时为 -1，会被同名成员遮蔽
            DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(bindPort))
                broadcast = true
                soTimeout = RECEIVE_TIMEOUT_MS
            }
        } catch (e: Exception) {
            finishToIdle(myGen, "主机启动失败：端口 $port 不可用（${e.message ?: e.javaClass.simpleName}）")
            return@coroutineScope
        }
        if (generation.get() != myGen) {
            runCatching { socket.close() }
            return@coroutineScope
        }
        serverSocket = socket
        launch { hostSendLoop(myGen, socket) }
        try {
            val buf = ByteArray(LanCoopProtocol.MAX_PACKET_BYTES)
            while (coroutineContext.isActive && generation.get() == myGen) {
                try {
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)
                    val parsed = LanCoopProtocol.parse(packet.data, packet.length) ?: continue
                    val sender = InetSocketAddress(packet.address, packet.port)
                    when (parsed.type) {
                        CoopPacketType.DISCOVER -> {
                            sendBestEffort(
                                socket,
                                sender,
                                LanCoopProtocol.encodeEmpty(CoopPacketType.HOST_HERE)
                            )
                        }
                        CoopPacketType.JOIN -> {
                            val key = keyOf(sender)
                            val isNew = !observers.containsKey(key)
                            if (isNew && observers.size >= maxObservers) {
                                // 人数已满：回复 BUSY，让观察者立即提示而不是等到超时
                                sendBestEffort(
                                    socket,
                                    sender,
                                    LanCoopProtocol.encodeEmpty(CoopPacketType.BUSY)
                                )
                            } else {
                                val existed = observers.put(key, ObserverEntry(sender, nowMs())) != null
                                sendBestEffort(
                                    socket,
                                    sender,
                                    LanCoopProtocol.encodeEmpty(CoopPacketType.WELCOME)
                                )
                                localSnapshot?.let { snap ->
                                    val seq = stateSeq.incrementAndGet()
                                    sendBestEffort(
                                        socket,
                                        sender,
                                        LanCoopProtocol.encodeState(seq, snap)
                                    )
                                }
                                if (!existed) postObserverCount(myGen)
                            }
                        }
                        CoopPacketType.HEARTBEAT -> {
                            observers[keyOf(sender)]?.lastSeenMs = nowMs()
                        }
                        CoopPacketType.LEAVE -> {
                            if (observers.remove(keyOf(sender)) != null) postObserverCount(myGen)
                        }
                        else -> Unit
                    }
                } catch (e: SocketTimeoutException) {
                    expireObservers(myGen)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SocketException) {
                    break
                } catch (e: Exception) {
                    // 单个坏包/瞬时异常忽略，继续监听
                }
            }
        } finally {
            closeUnlessHandedOff(socket)
        }
        // 非用户退出导致的接收循环结束（如网络接口异常/套接字错误）：不能停留在 HOST 假状态
        if (generation.get() == myGen) {
            finishToIdle(myGen, "主机网络异常，已停止联机")
        }
    }

    private suspend fun hostSendLoop(myGen: Int, socket: DatagramSocket) {
        var lastSent: MapSnapshot? = null
        var lastSentAt = 0L
        while (coroutineContext.isActive && generation.get() == myGen) {
            delay(SEND_INTERVAL_MS)
            val snap = localSnapshot ?: continue
            val now = nowMs()
            val changed = snap != lastSent
            val keepAlive = now - lastSentAt >= KEEPALIVE_INTERVAL_MS
            if (!changed && !keepAlive) continue
            val targets = observers.values.filter { now - it.lastSeenMs <= OBSERVER_TIMEOUT_MS }
            if (targets.isEmpty()) {
                lastSent = snap
                lastSentAt = now
                continue
            }
            val seq = stateSeq.incrementAndGet()
            val data = LanCoopProtocol.encodeState(seq, snap)
            for (o in targets) sendBestEffort(socket, o.endpoint, data)
            lastSent = snap
            lastSentAt = now
        }
    }

    private fun expireObservers(myGen: Int) {
        val now = nowMs()
        var removed = false
        val it = observers.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (now - e.value.lastSeenMs > OBSERVER_TIMEOUT_MS) {
                it.remove()
                removed = true
            }
        }
        if (removed) postObserverCount(myGen)
    }

    private fun postObserverCount(myGen: Int) {
        mainPost {
            if (generation.get() == myGen && role == NetRole.HOST) {
                val count = observers.size
                if (observerCount != count) observerCount = count
                val desired = if (count == 0) {
                    "主机中 · 等待观察者搜索加入"
                } else {
                    "主机中 · 已连接观察者 $count/$maxObservers"
                }
                if (statusText != desired) statusText = desired
            }
        }
    }

    private suspend fun runObserver(myGen: Int) = coroutineScope {
        val socket = try {
            DatagramSocket()
        } catch (e: Exception) {
            finishToIdle(myGen, "搜索主机失败：无法创建网络套接字")
            return@coroutineScope
        }
        if (generation.get() != myGen) {
            runCatching { socket.close() }
            return@coroutineScope
        }
        clientSocket = socket
        try {
            socket.broadcast = true
            socket.soTimeout = RECEIVE_TIMEOUT_MS
            val buf = ByteArray(LanCoopProtocol.MAX_PACKET_BYTES)

            // ---- 阶段 1：UDP 广播发现主机 ----
            val discover = LanCoopProtocol.encodeEmpty(CoopPacketType.DISCOVER)
            val searchStart = nowMs()
            var lastDiscoverAt = 0L
            var subnetTargets: List<InetAddress>? = null
            var host: InetSocketAddress? = null
            while (coroutineContext.isActive && generation.get() == myGen && host == null) {
                val now = nowMs()
                if (now - searchStart > SEARCH_TIMEOUT_MS) break
                if (now - lastDiscoverAt >= SEARCH_INTERVAL_MS) {
                    lastDiscoverAt = now
                    // 2026-12-17 真机实测：部分 Wi-Fi/Windows 下 255.255.255.255 不可达，子网广播 (x.x.x.255) 可直达；
                    // 两者从第一轮就同时发，保证快速发现。
                    if (subnetTargets == null) subnetTargets = subnetBroadcasts()
                    runCatching {
                        sendBestEffort(
                            socket,
                            InetSocketAddress(InetAddress.getByName("255.255.255.255"), port),
                            discover
                        )
                    }
                    subnetTargets?.forEach { addr ->
                        sendBestEffort(socket, InetSocketAddress(addr, port), discover)
                    }
                    directDiscoverTargets.forEach { target ->
                        sendBestEffort(socket, InetSocketAddress(target.address, port), discover)
                    }
                }
                try {
                    val p = DatagramPacket(buf, buf.size)
                    socket.receive(p)
                    val parsed = LanCoopProtocol.parse(p.data, p.length) ?: continue
                    if (parsed.type == CoopPacketType.HOST_HERE) {
                        host = InetSocketAddress(p.address, p.port)
                    }
                } catch (e: SocketTimeoutException) {
                    // 继续下一轮发现
                }
            }
            if (host == null) {
                finishToIdle(myGen, "未搜索到主机（请确认与主机连接同一 Wi-Fi）")
                return@coroutineScope
            }
            hostEndpoint = host

            // ---- 阶段 2：发送 JOIN，等待主机首包 STATE ----
            val join = LanCoopProtocol.encodeEmpty(CoopPacketType.JOIN)
            val joinStart = nowMs()
            var lastJoinAt = 0L
            var connected = false
            var rejectedBusy = false
            while (coroutineContext.isActive && generation.get() == myGen) {
                val now = nowMs()
                if (now - joinStart > JOIN_TIMEOUT_MS) break
                if (now - lastJoinAt >= JOIN_INTERVAL_MS) {
                    lastJoinAt = now
                    sendBestEffort(socket, host, join)
                }
                try {
                    val p = DatagramPacket(buf, buf.size)
                    socket.receive(p)
                    val parsed = LanCoopProtocol.parse(p.data, p.length) ?: continue
                    when (parsed.type) {
                        CoopPacketType.STATE -> {
                            val st = LanCoopProtocol.decodeState(parsed.payload) ?: continue
                            pendingRemote = RemoteState(st.seq, st.snapshot)
                            connected = true
                        }
                        CoopPacketType.BUSY -> rejectedBusy = true
                        else -> Unit
                    }
                    if (connected || rejectedBusy) break
                } catch (e: SocketTimeoutException) {
                    // 重发 JOIN
                }
            }
            if (!connected) {
                finishToIdle(
                    myGen,
                    if (rejectedBusy) "主机人数已满，暂时无法加入（请稍后再试）"
                    else "连接主机失败（主机无应答）"
                )
                return@coroutineScope
            }
            val hostDesc = host.address?.hostAddress ?: "主机"
            postOnMain(myGen) {
                if (role == NetRole.SEARCHING) {
                    role = NetRole.OBSERVER
                    statusText = "观察者模式 · 已连接 $hostDesc（仅查看）"
                }
            }

            // ---- 阶段 3：持续接收 STATE，心跳 + 超时检测 ----
            val heartbeat = LanCoopProtocol.encodeEmpty(CoopPacketType.HEARTBEAT)
            var lastStateAt = nowMs()
            var lastHeartbeatAt = 0L
            while (coroutineContext.isActive && generation.get() == myGen) {
                val now = nowMs()
                if (now - lastHeartbeatAt >= HEARTBEAT_INTERVAL_MS) {
                    lastHeartbeatAt = now
                    sendBestEffort(socket, host, heartbeat)
                }
                var hostLeft = false
                try {
                    val p = DatagramPacket(buf, buf.size)
                    socket.receive(p)
                    val parsed = LanCoopProtocol.parse(p.data, p.length) ?: continue
                    when (parsed.type) {
                        CoopPacketType.STATE -> {
                            val st = LanCoopProtocol.decodeState(parsed.payload) ?: continue
                            pendingRemote = RemoteState(st.seq, st.snapshot)
                            lastStateAt = nowMs()
                        }
                        CoopPacketType.BYE -> hostLeft = true
                        else -> Unit
                    }
                } catch (e: SocketTimeoutException) {
                    // 继续检查超时
                }
                if (hostLeft) {
                    finishToIdle(myGen, "主机已退出联机，已恢复本地操作")
                    break
                }
                if (nowMs() - lastStateAt > STATE_TIMEOUT_MS) {
                    finishToIdle(myGen, "与主机连接中断，已退出联机")
                    break
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (generation.get() == myGen) {
                finishToIdle(myGen, "联机异常：${e.message ?: e.javaClass.simpleName}")
            }
        } finally {
            closeUnlessHandedOff(socket)
        }
    }

    /** 切回 IDLE 并更新 UI（仅当 generation 未被外部 exit 改变时生效）。 */
    private fun finishToIdle(myGen: Int, message: String) {
        mainPost {
            if (generation.get() == myGen) {
                generation.incrementAndGet()
                cancelScope()
                val cs = clientSocket
                clientSocket = null
                if (cs != null) closeUnlessHandedOff(cs)
                val ss = serverSocket
                serverSocket = null
                if (ss != null) closeUnlessHandedOff(ss)
                observers.clear()
                hostEndpoint = null
                resetCommon()
                observerCount = 0
                role = NetRole.IDLE
                statusText = message
            }
        }
    }

    private fun postOnMain(myGen: Int, block: () -> Unit) {
        mainPost { if (generation.get() == myGen) block() }
    }

    private fun sendBestEffort(socket: DatagramSocket, endpoint: InetSocketAddress, data: ByteArray) {
        synchronized(sendLock) {
            runCatching {
                socket.send(DatagramPacket(data, data.size, endpoint.address, endpoint.port))
            }
        }
    }

    /** 在后台线程发告别包后关闭 socket（避免在主线程做网络发送触发 NetworkOnMainThreadException）。 */
    private fun sendFarewellAndClose(
        socket: DatagramSocket,
        targets: List<InetSocketAddress>,
        data: ByteArray
    ) {
        // 先登记归属：接收协程退出时不会抢先关闭 socket，保证告别包能真正发出
        farewellSockets.add(socket)
        val t = Thread({
            try {
                for (ep in targets) sendBestEffort(socket, ep, data)
            } finally {
                runCatching { socket.close() }
                farewellSockets.remove(socket)
            }
        }, "gesturemap-coop-farewell")
        t.isDaemon = true
        t.start()
    }

    private fun closeUnlessHandedOff(socket: DatagramSocket) {
        if (farewellSockets.contains(socket)) return
        runCatching { socket.close() }
    }

    private fun subnetBroadcasts(): List<InetAddress> {
        val result = ArrayList<InetAddress>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (nif in Collections.list(interfaces)) {
                if (!nif.isUp || nif.isLoopback) continue
                for (ia in nif.interfaceAddresses) {
                    val b = ia.broadcast
                    if (b is Inet4Address) result.add(b)
                }
            }
        }
        return result
    }

    private fun keyOf(endpoint: InetSocketAddress): String =
        "${endpoint.address?.hostAddress}:${endpoint.port}"

    private fun nowMs(): Long = System.currentTimeMillis()

    private companion object {
        const val SEND_INTERVAL_MS = 33L
        const val KEEPALIVE_INTERVAL_MS = 500L
        const val OBSERVER_TIMEOUT_MS = 3000L
        const val STATE_TIMEOUT_MS = 3000L
        const val HEARTBEAT_INTERVAL_MS = 1000L
        const val SEARCH_INTERVAL_MS = 300L
        const val SEARCH_TIMEOUT_MS = 6000L
        const val JOIN_INTERVAL_MS = 300L
        const val JOIN_TIMEOUT_MS = 2500L
        const val RECEIVE_TIMEOUT_MS = 250
    }
}

private fun postToAndroidMain(block: () -> Unit) {
    Handler(Looper.getMainLooper()).post(block)
}

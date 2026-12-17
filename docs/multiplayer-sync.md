# GestureMap 多人联机与标识点同步

> 2026-12-17 定案并实现。**全局规则：后续任何功能新增或更改，都必须同步评估/开发联机同步内容**（详见文末清单）。

## 1. 需求定案

- 主界面「创建主机」→ 当前用户为主机（开启 UDP 服务端）；其他用户「搜索主机」→ 自动发现并加入，成为观察者。
- 主机与观察者各自用**手势**把「标识点」对齐到现实同一位置与朝向（仅手势定位；二维码/图像追踪在 Space Pro Kotlin Spatial SDK 不可用）。
- **只有主机能操作地图**；观察者不能编辑任何地图内容，退出联机后恢复可操作。
- 主机的全部地图状态 1:1 同步给观察者（包括「跟随」，主机头显移动带动地图时观察者也同步看到移动）。
- **只同步 3D 内容，不同步 UI**；UI 只本机可见。
- 所有 3D 内容都是「标识点」子物体，只同步标识点局部坐标系下的局部数据。
- **标识点本身不同步**（它是各端本地对齐到现实锚点的多人联机锚点）。
- 观察者本地仍允许：开关/拖动自己的主界面、查看状态、「定位标识点」、「退出联机」；仍可执行地图操作按钮置灰、手部槽位控制停用。

## 2. 场景结构（标识点根节点）

```
SpatialView content（Stage 全局/局部转换基准 root 也在 content 下）
├─ root（恒等，坐标换算 + 手部控件可视化；本地）
├─ markerRoot（标识点，本地手势对齐；不持久化、不参与网络同步）
│   └─ frame（3D 地图整图：局部变换 = MapState 的 3D 状态）
│       ├─ base（底座）
│       ├─ clippedMesh（RawMesh 视口裁剪地图）
│       └─ procCity（程序化无限城市）
└─ win / helpWin / mapStatus / HUD / followHint / label / locateNotice（本地 UI，不在标识点下、不同步）
```

- 标识点局部坐标系：`MapState.basePos/baseRot` 以及 `posX/Y/Depth`、`rotX/Y/Z`、`mapScale` 等全部是相对 `markerRoot` 的局部量。
- 标识点只含**位置 + 绕 Y 水平朝向**（pitch/roll=0，与参考工程 `Mgr_LocateByGst` 一致）；初始为恒等变换，单机默认画面不变。
- **跟随修正**：`enableFollow/updateFollow` 必须传入「标识点局部坐标系下的头部位姿」（`GestureMapPage.readHeadInMarkerLocal()`）；观察者不执行 `updateFollow`，只应用主机快照。

## 3. 联机实现

### 3.1 状态与协议（`net/`）

- `content/MapSnapshot.kt`：`MapSnapshot` 数据类 + `MapState.captureSnapshot()/applySnapshot()`。
- `net/LanCoopProtocol.kt`：二进制 UDP 协议，包头 `magic(4B "GMP1") + version(1B=1) + type(1B)`，大端；`DEFAULT_PORT = 6650`。
- `net/LanCoopSession.kt`：`NetRole { IDLE, SEARCHING, HOST, OBSERVER }` 状态机 + 主机服务端 + 观察者发现/连接/心跳/超时。

| 包类型 | 方向 | 载荷 |
|---|---|---|
| DISCOVER | 观察者广播 → 主机 | 无 |
| HOST_HERE | 主机单播应答 → 观察者 | 无 |
| JOIN | 观察者 → 主机 | 无 |
| WELCOME | 主机 → 观察者 | 无 |
| STATE | 主机 → 所有观察者 | `seq(4B)` + `MapSnapshot(80B)`：19 个 float + flags 1B（bit0 followHead / bit1 circle）+ 3 个枚举 ordinal（renderStyle/city/region） |
| HEARTBEAT | 观察者 → 主机（1s） | 无 |
| LEAVE | 观察者 → 主机 | 无 |
| BYE | 主机 → 所有观察者 | 无 |
| BUSY | 主机 → 被拒观察者 | 无（观察者人数已达上限 `MAX_COOP_OBSERVERS = 8`；旧客户端忽略未知类型） |

**主机流程**：绑定 UDP `port` → 收到 `DISCOVER` 单播回 `HOST_HERE`；收到 `JOIN` 记录观察者 endpoint、回 `WELCOME` 并立刻发当前 STATE；状态变化即广播（节流约 30Hz：`SEND_INTERVAL_MS=33`），无变化每 500ms 保活；观察者 3s 无心跳移除；「退出联机」发 `BYE` 后关闭（告别包在后台线程发送，避免主线程网络异常）。

**观察者流程**：每 300ms 同时向 `255.255.255.255:6650` 与各网卡子网广播地址（如 `192.168.1.255`）发送 `DISCOVER`（真机实测部分 Wi-Fi/Windows 下仅子网广播可达，故两者首轮同发；测试可注入 `directDiscoverTargets`），等待首个 `HOST_HERE`（超时 6s）→ 每 300ms 发 `JOIN` 等待首包 `STATE`（2.5s 超时）→ `OBSERVER`；之后持续收 STATE + 每 1s 发 HEARTBEAT；收到 `BYE` 或 3s 无 STATE → 自动退回 IDLE 并恢复编辑。

**线程模型**：
- socket 收发全在 `Dispatchers.IO` 协程；Compose 状态（role/statusText/observerCount）只经 `mainPost` 在主线程更新；
- 主机：页面帧循环每帧 `coop.publishLocalSnapshot(mapState.captureSnapshot())`（@Volatile），发送协程读取；
- 观察者：收包写入 @Volatile `pendingRemote(seq, snapshot)`，帧循环主线程 `coop.consumeRemoteSnapshot()`（按 seq 去重）后送入 `content/ObserverInterpolator`：每帧对 `basePos/baseRot` 做指数逼近 + 四元数最短路径插值（18/s，跳变 >4m 直接贴齐，其余字段立即取最新快照），再 `mapState.applySnapshot()`；用于消除主机约 30Hz STATE 的跟随阶梯感；
- `generation` 代数防止退出/断开后旧协程回写。

### 3.2 同步字段与不同步内容

**同步（`MapSnapshot` 全部）**：
`basePos(x,y,z)`、`baseRot(x,y,z,w)`、`zoom`、`contentYawDeg`、`panX`、`panZ`、`posX`、`posY`、`posDepth`、`mapScale`、`range01`、`rotXDeg`、`rotYDeg`、`rotZDeg`、`followHead`、`circle`、`renderStyle`、`city`、`region`。

**字段的实际 3D 消费（2026-12-17 第二轮补齐）**：
- `city`：切换对应城市烘焙的 `ClippedMapMesh`（5 个城市均为真实 OSM 地图，本地范围统一 ±1142.2m × ±1105.4m，资源 `assets/maps/<city>_mesh.bin` + `<city>_atlas.png`）；各城市网格懒加载并缓存，切换时只切 `ModelComponent.isVisible`，仍统一挂在 `markerRoot → frame` 下、只同步城市枚举本身；观察者收到主机快照中的 `city` 后在帧循环里同样切换网格（`switchCityIfNeeded()`）。
- `renderStyle`：主机/观察者帧循环内 `ClippedMapMesh`、`ProceduralCityMesh` 与底座材质都按快照值切换 `PhysicallyBasedMaterial`（经典 / 夜景 / 线框 Line 填充）。
- `region`：按当前城市映射地标（`RegionOption.forCity(city)`）；切换城市时主机 `selectCity()` 会把 `region` 重置为 `ALL` 并重置内容平移/缩放/旋转，随下一帧快照同步。
- 新增编辑入口 `selectCity()` / `selectRenderStyle()` 均带 `MapState.readOnly` 门禁，主界面继续用 `canEdit` 置灰（观察者不可点）。
- 纯本地 UI（不同步）：主界面改名的「地图基座」标签、地区按钮列表按本地 `state.city` 展示、加载/切换提示 `lastAction`。

**不同步（本地）**：
`lastAction`、主界面窗口开关/拖动/位置、联机说明窗体开关/拖动/位置、地图状态窗体（基座上方 50cm，显示经纬度/渲染风格/基座风格，本地计算）、地标 POI 标签卡片（由同步后的 `region` 本地派生显示）、HUD、label、followHint、手部控件可视化、定位提示面板、定位模式状态、`markerRoot` 标识点位姿、`markerLocalized`、手部/头显数据。
**2026-12-17 第三轮新增（联机评估）**：
- 主窗体拖动防抖（`window/WindowDragController`）与联机说明窗体（`window/HelpWindow.kt`）：纯本地窗体位姿/UI，不进快照；观察者同样可开关/拖动自己本地的窗体。
- 地图状态窗体（`content/MapStatusPanel.kt`）：纯本地 UI，经纬度由本地 `MapState`（同步后的状态）反算显示，不同步。
- 地标 POI 卡片（`content/LandmarkCard.kt`）：纯本地 UI，按同步后的 `region/city` 本地派生位置与经纬度，不同步；观察者同样可见。
- 程序化城市边界过渡（`content/ProceduralCityMesh.kt`）：本地网格生成规则，不新增同步状态。
- 摇杆改为「世界推动方向 → 基座平面投影」映射（`content/MapGeo.kt`）：只改变本地如何把摇杆推动量转为 `panX/panZ`；`panX/panZ` 仍走原有快照字段 1:1 同步；观察者因角色门禁不执行摇杆 tick，不会越权。
- 3D 网格挂 `SortAsUIElementComponent(-0.5f)`：仅本机渲染排序，不影响同步数据。
- 平面检测不做（用户裁决定案）。

### 3.3 角色与输入门禁

- 观察者：`MapState.readOnly = true`（`apply/toggleShape/resetView/focusRegion/enableFollow/disableFollow/updateFollow` 直接忽略）+ `MapWindowHost(canEdit=false)` 所有地图编辑控件置灰；帧循环跳过 `slotRuntime.tick` 并清空手部控件可视化；右手开合切跟随被禁用。
- 观察者仍可用：双手合十开/关自己的主界面、拖动标题栏、主界面「定位标识点」「退出联机」。
- 退出联机/断线/主机退出：`role=IDLE` → `readOnly=false`、`canEdit=true`，恢复本地操作。
- 搜索中可点「退出联机」取消搜索。

### 3.4 标识点手势定位（`gesture/MarkerLocator.kt`）

- 移植参考工程 `Mgr_LocateByGst`：
  - 右手 `THUMB_TIP` = 标识点位置；
  - 右手 `THUMB_TIP → INDEX_TIP` 压平 Y 后水平方向 = 标识点朝向（`yaw = atan2(-dx, -dz)`，`quatFromEulerUnity(0, yaw, 0)` 使**局部 -Z（前方/正向，与地图基座和设备朝向同约定）指向食指方向**）；
  - 左手 `INDEX_TIP` 距右手 `THUMB_TIP` `< 0.03m` 确认并结束；
  - 10 秒超时结束，保留最后位姿；
  - 方向长度 `< 0.01m` 时沿用上次有效 yaw。
- 默认标识点（2026-12-17 用户要求）：首次拿到有效头显位姿时由 `defaultMarkerPose` 放到**设备下方 1m、水平朝向与设备一致**（`DEFAULT_MARKER_BELOW_HEAD_M=1.0`）；主机基座再相对它摆到面前 1.5m/低于设备 0.5m，即标识点局部「前方 1.5m、上方 0.5m」。定位时标识点跟随右手移动，基座仍在手前方 1.5m、上方 0.5m 的视野内（旧 `+Z` 约定会让基座在食指指向前方时转到用户身后）。
- 关节坐标：`HandTrackingProvider` 返回 Stage 全局坐标，页面用 `root.convertPositionFrom(...)` 转 content 局部后传入。
- 定位期间暂停双掌合十开关窗与手部槽位控制，显示本地提示面板 `LocateNoticePanel`（含剩余秒数/抬右手提示）；标识点不参与网络同步、不持久化。
- 任何一端都可随时重新定位；定位后 3D 内容随标识点整体移动（实时预览）。

## 4. 文件清单

| 文件 | 作用 |
|---|---|
| `content/MapSnapshot.kt` | 快照数据类 + capture/apply（同步状态的唯一权威定义） |
| `net/LanCoopProtocol.kt` | 二进制协议编解码（magic GMP1 / version / type / STATE） |
| `net/LanCoopSession.kt` | 角色状态机、主机 UDP 服务端、观察者发现/连接/同步 |
| `gesture/MarkerLocator.kt` | 手势标识点定位状态机 |
| `content/MapState.kt` | readOnly 门禁；basePos 注释改为标识点局部空间 |
| `content/GestureMapPage.kt` | markerRoot 子树、定位/联机接入、帧循环角色门禁、跟随坐标修正 |
| `window/MapWindow.kt` | 联机区/空间标识区 UI、canEdit 置灰、回调 |
| `content/SlotHudState.kt` | `LocateNoticePanel` 定位提示面板 |
| `AndroidManifest.xml` | `INTERNET`、`ACCESS_NETWORK_STATE` 普通权限 |
| 单测 | `MapSyncTest`、`MarkerLocatorTest`、`LanCoopProtocolTest`、`LanCoopSessionLoopbackTest` |

## 5. 全局规则：新增/更改功能必须同步联机同步

**适用范围**：任何新增或修改的功能/状态/交互，只要影响 3D/地图内容（可见或逻辑上属于地图状态），必须同步开发联机同步内容；纯本地 UI/提示需明确标注「不同步」。

**逐项检查清单**（每次功能变更对照执行）：

1. **数据**：新状态是否属于 3D 内容？
   - 是 → 在 `MapSnapshot` 增加字段，并更新 `MapState.captureSnapshot()/applySnapshot()`；
   - 是 → 更新 `LanCoopProtocol.encodeState()/decodeState()` 的字段布局与 `STATE_PAYLOAD_SIZE`（字段不兼容时同步递增 `VERSION`）；
   - 否（本地 UI/提示/窗口等）→ 不加入快照，确保仅本机可见。
2. **坐标系**：新的 3D 实体/变换是否挂在 `markerRoot → frame` 子树下？
   - 必须挂在标识点子树，保证只同步局部数据；不得把标识点自身位姿或 UI 混入快照。
3. **权限**：新功能的编辑入口是否同时受两重门禁？
   - `MapState.readOnly`（方法内部拦截）+ UI `canEdit`（置灰/禁用）；
   - 观察者不得通过新手势/新按钮/新快捷操作修改地图状态。
4. **同步时序**：新功能是否依赖每帧应用/重建（如 `ClippedMapMesh.updateIfChanged`）？
   - 观察者帧循环已每帧 `applySnapshot` + 应用变换 + 更新网格，确认新状态在 `applyMapTransform`/网格更新里被消费。
5. **测试**：
   - 更新 `MapSyncTest`（快照往返 + 只读门禁）；
   - 更新 `LanCoopProtocolTest`（若改协议）；
   - 运行 `.\gradlew.bat :app:testDebugUnitTest`；
   - 双机/真机回归：主机操作 1:1 同步到观察者、观察者不能操作、UI 不同步、退出/断线恢复。
6. **文档**：在 `docs/multiplayer-sync.md` 与（必要时）`README.md` 更新同步说明；提交时在变更说明中写清同步范围。

## 6. 已知限制与验证状态

- 2026-12-17 已验证：真机 PB3110 作为主机时，PC 端 `tools/net_test_observer.py` 可通过子网广播 `DISCOVER` 发现主机、`JOIN` 收到 `WELCOME` + `STATE`（seq 递增、0.5s 保活，默认快照 `zoom=1.0 basePos=(0,0.92,-0.95)`）；有限广播 `255.255.255.255` 在该 Wi-Fi 下未达主机（已改为子网广播首轮同发）。
- 2026-12-17 已验证：真机 + 模拟器（用户实测联机成功）——模拟器启动即自动打开主界面（临时验证包），经 PC UDP 中转与真机主机互联（中转日志确认 `DISCOVER/HOST_HERE` 双向收发）。
- 模拟器联调注意（PICO Emulator OS 6.2.0，`emulator-5554` / `PicoGestureItv_62`）：
  1. **SDK 兼容**：OS 6.2.0 系统框架 `ViewAttachment` 缺少 `setMaterialBackgroundType(I)V`，SDK 6.3.4 创建任何 `AttachmentPanel` 会抛 `NoSuchMethodError` 崩溃；模拟器验证包需临时把 `gradle/libs.versions.toml` 的 `spatialBom` 改为 `6.2.8` 构建（真机正式包仍为 6.3.4）。
  2. **NAT 网络**：模拟器为 QEMU user-mode NAT（10.0.2.16/24），只能访问宿主机回环 `10.0.2.2`，无法直连真机网段（192.168.1.x）；先在 PC 启动 `python tools/emulator_udp_relay.py --device <真机IP>`（监听 UDP 6650 并转发到真机 6650），并在模拟器验证包临时设置 `LanCoopSession(directDiscoverTargets = listOf(InetSocketAddress("10.0.2.2", 6650)))`（协议载荷不经过中转修改）。
- 真机双机（两台 PICO Space Pro）联调、真机作为观察者搜索、标识点手势对齐与 UI 不同步的实机验收尚未进行（当前已通过 JVM 单测：协议、快照、定位状态机、UDP 回环联机会话）。
- 跟随 1:1 同步：主机跟随头显移动时 `basePos/baseRot` 每帧变化，通过 ~30Hz STATE 广播给观察者；观察者端 `ObserverInterpolator` 做逐帧平滑（2026-12-17 补齐），单测 `ObserverInterpolatorTest` 覆盖。
- 多观察者支持（端点 Map），单主机上限 `MAX_COOP_OBSERVERS = 8`：满员后对新的 JOIN 回 BUSY，观察者立即提示「主机人数已满，暂时无法加入（请稍后再试）」并回到 IDLE（2026-12-17 补齐，回环测试覆盖）。
- 协议版本 1 未做跨版本兼容（双方需同一 APK 版本）；`RegionOption` 为多城市追加了新枚举项（保留原有 0–4 序号与 81B 载荷布局不变），旧版 APK 遇到新序号会丢弃 STATE，需同版本联机。新增 BUSY=9 包类型不改变 STATE 布局，旧客户端会忽略该未知类型。

# 掌驭城境 · GestureMap（PICO Spatial 3D 城市地图）

PICO Spatial SDK（Kotlin + SpatialUI/Compose）原生空间应用：在 PICO OS 6 的 Full Space（DefaultStage Mixed）中用手势操控可交互的 3D 城市地图。支持 5 个真实 OSM 城市（上海·陆家嘴 / 北京·国贸 / 深圳·福田 / 广州·珠江新城 / 杭州·钱江新城），推离烘焙区域后进入无限程序化城市（持续生成新街区/建筑），并有主界面窗口、基座上方状态窗体、联机说明窗体、掌上控件可视化、跟随锁定、多设备联机同步与标识点对齐。

## 当前状态

- 已完成：PICO Spatial SDK 6.3.4 原生工程，已迁移 **Full Space**（`DefaultStage`，Mixed，`HAND_TRACKING` 运行时权限）。
- 地图内容：5 城市真实 OSM 建筑挤出（烘焙为 `assets/maps/<city>_mesh.bin` + `<city>_atlas.png`，统一范围 ±1142.2m × ±1105.4m）+ 运行时 `ClippedMapMesh` 视口裁剪（方形/圆形）+ `ProceduralCityMesh` 无限程序化城市。
- 渲染风格三档（经典 / 夜景 / 线框）真实切换 PBR 材质；底座（“地图基座”）支持方形/圆形双实体切换。
- 多窗体：双手合十主界面（732×577dp×0.62，可捏标题栏拖动）、地图状态窗体（基座上方 50cm，显示经纬度/渲染风格/基座风格等）、橙色「联机说明」按钮打开的联机说明窗体；3D 网格挂 `SortAsUIElementComponent(-0.5f)`，2D 面板不被 3D 遮挡。
- 实测加载耗时（PICO Space Pro，B3110，`adb logcat -s GestureMap`）：RawMesh 裁剪地图创建约 **0.3–0.5 s**。
- 地图缩放/位置常量在 `content/MapState.kt`（`MAP_SCALE=0.00037`、`MAP_BASE_Y=0.92`、`MAP_BASE_Z=-0.95`、默认水平）。

## 环境

- Android Studio 2025.1.x+（本机 2026.2.2）
- PICO Spatial SDK BOM **6.3.4**（Maven 仓库 `artifact.bytedance.com/repository/Volcengine` + Google/MavenCentral）
- Android SDK Platform 35（compileSdk/minSdk 35），Kotlin 2.1.20，AGP 8.13.2，Gradle 8.13
- JDK 21（本机 `C:\Users\15266\.pico\primer-cli\jdk\jdk-21.0.13.0.2+1`，或 Android Studio 自带 JBR）
- 设备：PICO Space Pro（adb 设备 `PB3110MGLB140096B`，model B3110 / swan，PICO OS 6）

## 构建 / 安装 / 运行

```powershell
$env:JAVA_HOME = "C:\Users\15266\.pico\primer-cli\jdk\jdk-21.0.13.0.2+1"
.\gradlew.bat :app:assembleDebug
adb uninstall com.gesturemap.spatial
adb install app\build\outputs\apk\debug\app-debug.apk
pico-cli app launch com.gesturemap.spatial
adb logcat -s GestureMap        # 查看 map load start / map loaded in N ms
```

截图：`pico-cli capture screenshot --spatial --size 1920x1080 --out shot.png`。

## 3D 地图资产流水线

数据来源：OpenStreetMap（© OpenStreetMap contributors，ODbL 1.0），通过 OSM API 抓取陆家嘴 bbox（121.489–121.513 E，31.227–31.247 N，3×3 分块）。

```powershell
# 1. 抓取 OSM（本机 GitHub/OSM 直连不通，使用本机代理 127.0.0.1:7897）
$env:OSM_PROXY = "http://127.0.0.1:7897"
python tools\mapgen\fetch_osm.py --nx 3 --ny 3

# 2. 烘焙 GLB（默认 1280 底图纹理）
python tools\mapgen\build_map_glb.py
# 可选：--texture-size 1024（更快）/ 1536 / 2048（更清晰）；--height-scale 1.2（建筑加高）
```

Python 依赖：`numpy pillow shapely earcut requests`。输出：`app/src/main/assets/maps/lujiazui.glb`、`tools/mapgen/out/lujiazui_ground.jpg`、`tools/mapgen/out/map_meta.json`（地标坐标，供后续标签/交互使用）。

## 实测结论（加载速度相关）

| 方案 | GLB 体积 | 真机加载耗时 | 结果 |
|---|---|---|---|
| 2048 纹理 + uint16 索引 + float 顶点 | 2.75 MB | 0.58–0.76 s | 可用 |
| 1536 纹理 | 2.49 MB | 0.46 s | 可用 |
| **1280 纹理（当前默认）** | **2.37 MB** | **0.42–0.54 s** | **采用** |
| 1024 纹理 | 2.26 MB | 0.32 s | 可用，近看略糊 |
| Draco 压缩 + WebP | 0.55 MB | 0.93 s | 可加载但解码更慢，弃用 |
| `KHR_mesh_quantization`（glTF-Transform quantize） | 1.99 MB | 17 ms 失败 | PICO Spatial SDK 6.3.4 报 `INVALID_CONTENT`，不可用 |
| `EXT_meshopt_compression`（Meshopt） | 0.72 MB | 16 ms 失败 | 同上，不可用 |

结论：PICO Spatial SDK 6.3.4 的 glTF 加载器对 KHR_mesh_quantization / EXT_meshopt_compression 实际不支持；保持裸 float 顶点 + uint16 索引 + JPEG 纹理、通过控制纹理分辨率来提速最稳。

## 手势交互与主界面（已接入，真机验证中）

已从 `DefaultWindowContainer`（Shared Space）迁移到 `DefaultStage`（Full Space，Mixed），并申请 `com.picovr.permission.HAND_TRACKING` 运行时权限。手势算法/槽位仲裁/掌上控件可视化/窗口位姿直接移植自 GestureItv（`gesture/`、`content/SlotControlRuntime.kt`、`content/HandControlsViz.kt`、`window/`），绑定表改为地图语义（`gesture/slot/ControlBinding.kt`）：

| 控件 + 操作者 | 属性 | 说明 |
|---|---|---|
| 左手四指环 + 左拇指 | `MAP_ZOOM` | 比例尺（视口不变、内容缩放） |
| 左手四指环 + 右食指 | `MAP_CONTENT_YAW` | 地图内容绕中心 Y 轴旋转（2026-12-17 方向取反，速度不变） |
| 左手掌心 + 右食指 | `MAP_JOYSTICK` | 虚拟摇杆（JumpNeverEnd 语义）：右手食指按压掌心圆盘推动；**按手指推动的世界坐标方向移动内容**（投影到基座平面，与基座/整图旋转、倾角、内容 Yaw 无关：推向我后方=内容朝我后方移动），速度 = 每秒当前显示尺寸的 15% |
| 左手大鱼际/小鱼际/虎口 + 右食指 | `MAP_POS_Y / MAP_POS_X / MAP_POS_DEPTH` | 地图位置 |
| 右手四指环 + 右拇指 | `MAP_SCALE` | 整图大小（含底座） |
| 右手四指环 + 左食指 | `MAP_RANGE` | 显示内容范围（底座半径/长宽） |
| 右手大鱼际/小鱼际/虎口 + 左食指 | `MAP_ROT_Y / MAP_ROT_X / MAP_ROT_Z` | 整图（含底座）旋转 |
| 右手掌心 + 左食指 单击 | `TapAction.TOGGLE_SHAPE` | 方形 / 圆形切换 |

- 地图默认**水平**显示（`MAP_TILT_DEG = 0`）；俯仰/整图旋转由右手三条直滑条（`MAP_ROT_X/Y/Z`）调节。
- 场景拆三层（`content/MapState.kt` 的 `MapEntities`）：`frame`（整图位姿）→ `base`（程序生成底座，方形/圆形网格，GLB 自带 BaseSlab 已移除）+ `content`（渲染出的地图 GLB）。**摇杆平移 `panX/panZ`、比例尺 `zoom`、内容旋转 `contentYaw`、地标聚焦只作用于 content；base 底座在这些操作下不动。**
- 左手掌心为虚拟摇杆：可视化改为「底盘环 + 盘内触点」（不再画环形滑条高光弧），右手食指按压推动；世界方向映射见 `content/MapGeo.kt` 的 `worldPushToContentPan()`（推动向量 Stage→content 局部→frame 逆旋转→投影基座平面 XZ，`panX/panZ` 增量与内容 Yaw 无关），速度 = 每秒当前显示尺寸的 15%（`MapState.joystickSpeedLocalM`）。
- 主界面拖动防抖（2026-12-17，移植 GestureItv 方案，`window/WindowDrag.kt`）：打开时冻结锚点、拖动会话基准取当前目标（不每帧重算锚点）、输入 3 帧中位数 + 0.5 低通并夹 ±0.6、异常事件丢弃、单帧步长 ≤1.2cm、到位死区 0.6mm；未拖动时窗体固定在空间不随头抖。联机说明窗体使用独立控制器。
- 多窗体（2026-12-17）：
  - **地图状态窗体**（`content/MapStatusPanel.kt`，460×280dp×0.85）：固定在基座顶面中心上方 50cm（`WindowPose.STATUS_ABOVE_M`），每帧朝向用户；显示当前城市、当前视口中心经纬度（`MapState.currentViewGeo()`）、渲染风格、地图基座风格、比例尺/范围、跟随状态。
  - **联机说明窗体**（`window/HelpWindow.kt`，700×600dp×0.64）：主界面标题栏橙色「联机说明」按钮打开；说明如何联机（同一局域网 UDP 6650）、如何同步坐标（标识点手势对齐）、同步范围与只读规则、常见问题；可拖动标题栏、右上角关闭，纯本地 UI 不参与同步。
  - **3D/2D 渲染顺序**：底座、城市裁剪网格、程序化城市实体均挂 `SortAsUIElementComponent(-0.5f)`（SDK 官方 FAQ：3D 与 2D UI 默认不自动排序，负偏置使 3D 排后），保证状态窗体/主界面不被 3D 地图建筑遮挡。
  - **地标 POI 标签卡片**（`content/LandmarkCard.kt`）：选中具体地标（`region != ALL`）时显示在该地标正上方（高度 460 地图本地米，随内容 pan/zoom/整图变换与标识点一起定位，卡片朝向用户），显示地标名、所属城市、经纬度（`geoFromMapLocal`）与地图局部坐标；全景时自动隐藏；纯本地 UI 不参与同步。
- 平面检测（PlaneTracking）按用户 2026-12-17 决定**不做**：地图位置/朝向已可由手势滑条与标识点定位调整，无需贴桌检测。
- 右手两次开合（`HandOpenCloseGesture` 双击）切换「3D 内容跟随锁定」：开启后地图随头部 6DoF 移动（冻结开启瞬间相对位姿），关闭后固定在当前空间位置；主界面也有「跟随：开/关」按钮。跟随开启时头部右上方显示 HUD 提示「右手快速开合两次关闭跟随」（`SlotFollowHintPanel`，与 GestureItv 同构），关闭即隐藏。
- 左手两次开合（2026-12-17）：把地图基座位置重置到当前用户面前（水平前方 0.95m、低于头部 0.68m、基座朝向对齐用户水平朝向；清空位置偏移并关闭跟随），**不改变**缩放、旋转、内容平移与基座形状（`MapState.resetBaseToUserFront`）。
- 主界面「复位视图」（2026-12-17）：在左手开合基础上**额外**重置缩放与旋转等全部视图状态（zoom/mapScale/range、contentYaw、panX/panZ、rotX/Y/Z、圆/方基座、地区回全景），并把基座移到用户面前（`MapState.resetViewToUserFront`）。
- 双手合十（`TwoPalmCloseGesture`，minHold 120ms）开/关主界面：窗体 732×577 dp、0.62 缩放放在头前 0.49m、视平线下 0.18m（`window/WindowPose.kt`），标题栏可捏住拖动；主界面打开期间手部控制全停用（`slotRuntime.reset()` + 隐藏控件），再次合掌关闭后恢复。
- 主界面内容（`window/MapWindow.kt`）：城市（上海·陆家嘴 / 北京·国贸 / 深圳·福田 / 广州·珠江新城 / 杭州·钱江新城，均为真实 OSM 地图，可 1:1 联机切换）、地区地标定位（随当前城市展示 5 个地标）、比例尺、显示范围、渲染风格（经典/夜景/线框，真实材质切换）、地图基座（方形/圆形，双底座实体切换 + 圆形侧壁绕序修复）、跟随开关、复位视图；标题栏橙色「联机说明」按钮（本地 UI，观察者也可点击查看）。
- 调试开关：`content/GestureMapPage.kt` 的 `DEBUG_OPEN_WINDOW_AT_START`（true=启动即打开主界面用于截图验证，提交前保持 false）；`DEBUG_VIEW_PROC_CITY`（临时平移到陆家嘴外截图验证无限城市，提交前 false）；`DEBUG_SHOW_FOLLOW_HINT`（临时强制显示右上角跟随提示截图验证，提交前 false）。
- 应用中文名「掌驭城境」，启动图标 `res/mipmap-xxxhdpi/ic_spatial_launcher.png`（1024×1024，手势光环 + 无限 3D 城市主题）；PICO OS 6 空间桌面读取 `icon.3d.list` / `icon.sdf.list`，由 `python tools\mapgen\make_layered_icons.py` 从 2D 图标生成分层背景/前景与 SDF（`res/drawable/icon_3d_layer_0/1.png`、`icon_3d_sdf_0/1.png`），替换模板默认占位图标。
- 真机日志（`adb logcat -s GestureMap SlotCtr RealHandSource`）：Full Space 启动、地图加载 308–333 ms、手部 25 关节/双手 SUPPORTED、摇杆 `owner=L_PALM/INDEX prop=MAP_JOYSTICK` 实测可进入 ACTIVE、`glb BaseSlab removed=true`。

## 视口裁剪（已实现，RawMesh 动态网格）

- 烘焙：`python tools\mapgen\bake_clip_mesh.py` 从 `lujiazui.glb` 生成 `assets/maps/lujiazui_mesh.bin`（V=54980 / T=19774，pos+normal+uv+indices）与 `lujiazui_atlas.png`（1280×1408：地面贴图 + 底部色板，RGBA）。
- 运行时：`content/ClippedMapMesh.kt` 创建动态 RawMesh（stride 36：POSITION/NORMAL/UV0/COLOR），把 content 变换到固定视口坐标后裁剪：方形视口 = 4 平面、圆形视口 = 64 边凸多边形 Sutherland–Hodgman；完全在内的三角形复用原索引、跨界的插值裁剪、全外的丢弃。参数（摇杆 panX/panZ、zoom、contentYaw、range、circle、region）变化才重建，静止不更新；真机实测单次更新 1.4–8.6 ms。
- 验证：默认方形全图 PBR 渲染正常（`m22_pbr.png`）；强制圆形+zoom2+range50%+偏移+旋转 25° 截图确认圆盘裁剪（`m23_circle.png`，kept=2253 / clipped=118 / dropped=17403）。
- 2026-12-17 真机问题修复：①裁剪新增顶点原先对白色顶点色（位模式 NaN）做浮点插值，会产生 0x7FC00000 蓝色顶点导致边缘色块异常——改为直接写回白色位模式；②每次重建完整清零并上传整段索引缓冲（共享内存残留旧索引会按新顶点位置渲染出底座之外的残影建筑），并加入 `maxOver` 越界诊断日志；③圆形底座侧壁绕序修正（此前朝向内侧被背面剔除）；底座改为方形/圆形双实体按 `isVisible` 切换，避免运行时替换 mesh。
- 多城市烘焙：`python tools\mapgen\fetch_osm.py --south ... --west ... --north ... --east ... --out tools\mapgen\data\<city>` → `python tools\mapgen\build_map_glb.py --city <city> --osm ...` → `python tools\mapgen\bake_clip_mesh.py --glb tools\mapgen\out\<city>.glb --out-bin app\src\main\assets\maps\<city>_mesh.bin --out-atlas app\src\main\assets\maps\<city>_atlas.png`；各城市中心瓦片统一物理范围 ±1142.2m × ±1105.4m，深圳福田顶点数超过 65535，`ClippedMapMesh` 已改用 `UNSIGNED_INT` 索引。
- **3×3 真实地图瓦片（2026-12-17 扩围）**：每个城市现在预烘焙为中心 + 周边 8 块瓦片（共约 6.85km × 6.63km 真实 OSM 地图，5 城共 40 块）：
  - 抓取：`python tools\mapgen\fetch_city_tiles.py [city...]` → `tools\mapgen\data\<city>\tiles\t<dx>_<dz>\osm_merged.xml`（单块 2.3km 一次请求，过大自动 2×2 拆分合并；本机走代理）。
  - 烘焙：`python tools\mapgen\bake_city_tiles.py [city...]` → 每块经 `build_map_glb.py --tile-x dx --tile-z dz --texture-size 512` 与 `bake_clip_mesh.py` 生成 `assets/maps/tiles/<city>_t<dx>_<dz>_mesh.bin` + `_atlas.png`（512×640 图集）；瓦片投影原点统一为城市中心，运行时坐标无缝拼接。
  - 运行时：`ClippedMapMesh` 自动从顶点计算本瓦片范围用于视口外快速跳过；`GestureMapPage` 切换城市时立即加载中心瓦片，周边 8 块按距离排队每 450ms 错峰预加载（`preloadNextTile`），切城销毁旧瓦片；`ProceduralCityMesh` 真实排除范围扩至 3×3（±3426.6m × ±3316.2m），程序化城市只在完整真实区域之外生成。
  - 体积：40 块瓦片源文件 bin 58.71 MB + atlas 15.23 MB，APK 内压缩后约 23.87 MB；debug APK 由 54.56 MB 增至 **73.54 MB**（2026-12-17 实测）。
- RawMesh 踩坑（COLOR 必须显式声明、UV V 翻转、sampler 关闭 mipmap、buffer.position(0)）详见 `docs/clipping-notes.md`。

## 无限程序化城市（2026-12-17 新增）

- 图集：`python tools\mapgen\make_city_atlas.py` → `assets/maps/city_atlas.png`（1024×512，8 列×4 行 128px 格：地面格 8 种 + 立面 16 种 + 屋顶 8 种）。
- 运行时：`content/ProceduralCityMesh.kt` 第二个动态 RawMesh（与 `ClippedMapMesh` 同布局 stride 36 / COLOR 必须显式白 / sampler 关闭 mipmap / 先 `position(0)`），挂载在 `frame` 下、与陆家嘴内容共用同一 frame 本地视口坐标与同一套视口裁剪（方形 4 平面 / 圆形 64 边形 Sutherland–Hodgman）。
- 世界规则：200m 网格，每格铺沥青 + 内缩 14m 的 172m 地块（人行道/公园/广场/庭院），2×2 地块位按坐标哈希确定性生成 0~4 栋建筑：高度 12~320m（高层优先玻璃幕墙），约 1/128 街区生成 260~420m 阶梯地标塔楼；同一世界坐标永远同一结果，无需缓存，理论上推多远都持续出现新模型。
- 真实区域 `[-1142.2, 1142.2]×[-1105.4, 1105.4]` 由烘焙陆家嘴地图独占：程序化地面矩形先「减去真实区域」再裁剪，建筑跳过与真实区域相交者；无重叠/z-fight。
- **烘焙边界过渡（2026-12-17）**：贴邻真实城市的 0–220m 绿化缓冲带强制公园/人行道地块并只生成低层建筑（14~32m），220–420m 建筑高度从 0.30 平滑升高到 1.0，≥420m 才允许 260~420m 地标塔楼；避免真实地图边缘突然出现 200–400m 高楼墙。
- 视口完全离开陆家嘴时，`ClippedMapMesh` 提前清空索引跳过 5.5 万顶点变换（只画程序化城市）；参数（摇杆 pan、zoom、contentYaw、range、circle、region）变化才重建，静止不更新，日志标签 `ProcCity` 输出耗时/blocks/buildings/verts/overflow。
- **后台预生成（2026-12-17 性能修复）**：`ProceduralCityMesh` 改为后台 `ProcCityGen` 线程用独立实例按最新视野参数预生成网格（真机 compute≈10.8ms 后台），主线程帧循环只拷贝结果并上传 RawMesh（≈1.2ms），进入新区域不再阻塞主线程（日志 `proc update(worker)`）。
- **说明**：烘焙范围外建筑是确定性哈希程序化生成，不是真实 OSM 数据；实时 OSM 在离线环境不可行，真实周边需离线抓取更大 bbox 并拆多瓦片（当前仅含各城市中心约 2.3km 真实地图）。
- **标识点定位图**：`assets/ring/locate_hand_back.png` 右手手背发光图（拇指/食指与锚点箭头高亮，保留旧 `locate_hand.png`）；提示面板显示图+文字；3D 定位标识 `MARKER_HAND_ID` 为**手背图、水平平躺、不再朝向用户**，位置与旋转完全跟随 `markerRoot` 锚点（定位中跟随右拇指位置与拇指→食指朝向，完成后固定在标识点位姿），便于各端判断锚点是否对齐（本地 UI 不同步）。
- 调试图集与真机日志：`adb logcat -s GestureMap ProcCity ClippedMap`。

## 多人联机与标识点同步（2026-12-17 新增）

- 主界面「创建主机」→ 本机开启 UDP 服务端（端口 6650，魔数 `GMP1`）；其他设备「搜索主机」→ UDP 广播自动发现并加入成为观察者；「退出联机」恢复本地操作。
- 主机与观察者各自用**手势**把「标识点」对齐到现实同一位置与朝向（右手拇指尖=位置，右食指指向=朝向，左食指尖靠近右拇指确认，10s 超时；对应参考工程 `Mgr_LocateByGst`）。
- 所有 3D 内容挂在 `markerRoot`（标识点）→ `frame`（base/clippedMesh/procCity）子树下；只同步标识点局部数据；**标识点本身不同步**、**UI 不同步**。
- 主机地图状态 1:1 同步给观察者（`MapSnapshot`：basePos/baseRot、zoom/contentYaw/pan、posXYZ、mapScale/range、rotXYZ、followHead、circle、renderStyle、city、region），含「跟随」；观察者只读（`MapState.readOnly` + UI 置灰 + 手部槽位停用），仍可开关/拖动本地主界面、定位标识点、退出联机。单主机最多 8 个观察者（BUSY 提示）；观察者端跟随位姿平滑（`ObserverInterpolator`）。
- 协议/线程/文件清单与**后续功能同步联机检查清单**见 `docs/multiplayer-sync.md`；项目级刚性规则见根目录 `CODELY.md`（任何功能新增/更改必须同步开发联机同步内容）。
- 单测：`MapSyncTest`、`MarkerLocatorTest`、`LanCoopProtocolTest`、`LanCoopSessionLoopbackTest`（`.\gradlew.bat :app:testDebugUnitTest` 全通过）；真机双机联调待验收。

## 提交材料（2026-12-18 整理，截止 2026-12-19 09:00）

- 提交表单逐字段文案：`submit/提交文案.md`；手势与联机说明：`submit/操作说明.md`；人工提交步骤：`submit/提交检查清单.md`。
- 平台素材（Vibe Lab 规范，`submit/platform/`）：
  - `icon_1024.png`：1024×1024，与应用内实际启动图标 `res/mipmap-xxxhdpi/ic_spatial_launcher.png` **逐像素一致**（`icon_1024.jpg` 为同像素 JPG 备份，表单只收 JPG 时使用）。
  - `poster_16x9_2560x1440.jpg`（16:9 宣传海报）、`poster_1x1_1024x1024.jpg`（1:1 海报）。
  - `detail_01_main_window.jpg` … `detail_06_circle_poi.jpg`：6 张 2560×1440 详情页图（取自宣传视频实机画面）。
  - `video_cover_2560x1440.jpg`：宣传视频封面。
- 可安装包：`submit/apk/GestureMap_v1.0.0_release.apk`（71.04 MB，自签 release，APK Signature Scheme v3；SHA-256 `f01cab01a72afa6f91912101b53f18a98e04012704d6efef9c661dd847daadb9`）。已在真机 PB3110 按「先卸载旧包再安装」验证安装、启动与地图初始化日志正常。
- 签名 keystore：`keystore/gesturemap-release.jks`（不入库），别名与口令存 `.codely-cli/release-keystore.txt`（不入库）。
- 宣传视频：`submit/video/GestureMap_promo_1080p.mp4`（87.51 MB，1920×1080，3:39.8，H.264/AAC；由 279 MB 原始录屏两遍编码压制，满足 Vibe Lab ≤100MB）。
- 素材生成脚本：`tools\submission\make_submission_assets.py`（从宣传视频与图标源一键重建平台素材）。
- 代码仓库：公开 GitHub 仓库（MIT，见 `LICENSE`）；本地已初始化 Git 并提交，推送命令见 `submit/提交检查清单.md`。

## 待真机人工回归（不影响本次提交材料）

- 双机联机回归验收、部分新功能真机手势验收。
- 已明确跳过：平面检测贴桌（用户 2026-12-17 决定）。
- 已知限制：协议版本不兼容时直接丢弃 STATE（需同版本 APK）；标识点不持久化；新城市为 OSM 基础挤出（已按 OSM height 标签保留真实超高层至 620m，广州塔/广州周大福金融中心按名称补高度，无手工地标建模）。
- 2026-12-17 遗留项补齐：单主机观察者上限 8 人（满员回 BUSY 提示）；观察者端 `ObserverInterpolator` 对 `basePos/baseRot` 逐帧平滑（消除 30Hz STATE 跟随阶梯感）；国贸/福田/珠江新城/钱江新城重新烘焙（最高 528/599.1/600/280m）。

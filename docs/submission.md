# 掌驭城境 · GestureMap 提交清单（PICO Space Program 2026 中国区原生赛道）

> 截止时间：2026-12-19 09:00（Asia/Shanghai）。本文件为提交材料与现场检查清单，提交前逐项确认。
>
> **2026-12-18 更新**：最终提交材料、平台素材、release 签名 APK、逐字段表单文案与人工步骤已整理到 `submit/`（入口：`submit/提交检查清单.md`、`submit/提交文案.md`、`submit/操作说明.md`）。本文件保留为功能说明与早期验证记录，其中「尚未执行/待补齐」勾选项以 `submit/提交检查清单.md` 的最新状态为准。

## 1. 基本信息

- 应用名称：**掌驭城境**（GestureMap）
- 包名：`com.gesturemap.spatial`
- 技术栈：PICO Spatial SDK 6.3.4（Kotlin 2.1.20 + SpatialUI / Compose），Full Space（`DefaultStage`，Mixed），`HAND_TRACKING` 运行时权限
- 设备：PICO Space Pro（PB3110MGLB140096B，PICO OS 6）
- 当前 APK：`app/build/outputs/apk/debug/app-debug.apk`（**73.54 MB**，debug 构建；含 5 城各 3×3 真实 OSM 瓦片，正式提交可改 release 构建，需自备签名配置）
- 最小/目标 SDK：35

## 2. 已实现功能（提交说明素材）

1. **多城市 3D 地图**：上海·陆家嘴 / 北京·国贸 / 深圳·福田 / 广州·珠江新城 / 杭州·钱江新城（真实 OSM 建筑挤出）；每城已扩围为 3×3 瓦片（中心 + 周边 8 块，约 6.85km × 6.63km 真实地图），运行时中心瓦片立即加载、周边瓦片每 450ms 错峰预加载、切城销毁旧瓦片；主界面可切换城市与地标。
2. **视口裁剪（RawMesh 动态网格）**：方形 / 圆形基座剪裁到固定视口，裁剪边缘顶点色/索引缓冲修复；圆形侧壁绕序修复；福田 >65535 顶点改用 32 位索引。
3. **无限程序化城市**：陆家嘴烘焙区域外按 200m 街区网格确定性生成建筑与地标塔楼，推多远都有内容；2026-12-17 新增烘焙边界绿化缓冲带 + 建筑高度渐变过渡。
4. **手势交互（掌上控件可视化）**：左手四指环（缩放/内容旋转）、左手掌心摇杆（**按手指推动的世界方向在基座平面内移动内容**，与基座/内容角度无关）、左手三条直滑条（地图位置）、右手四指环（整图大小/显示范围）、右手三条直滑条（整图旋转）、右手掌心单击（地图基座方形/圆形切换）、右手两次开合（跟随锁定）、双手合十（开/关主界面）。
5. **三档渲染风格**：经典 / 夜景 / 线框，真实切换 PBR 材质（地图、程序化城市、底座）。
6. **多窗体**：主界面（可捏标题栏拖动，已按 GestureItv 方案解决拖动抖动）；地图状态窗体（基座上方 50cm，显示当前经纬度、渲染风格、基座风格、比例尺/范围、跟随状态）；橙色「联机说明」按钮打开联机说明窗体。
7. **3D/2D 渲染排序**：3D 网格挂 `SortAsUIElementComponent(-0.5f)`，状态窗体/主界面不被 3D 建筑遮挡。
8. **地标 POI 标签卡片**：聚焦地标时在对应地标上方显示名称、城市、经纬度与地图坐标。
9. **多人联机与标识点同步**：主机创建 / 观察者搜索加入（同一局域网 UDP 6650）；各端本地手势对齐「标识点」到现实同一位置；主机 1:1 同步全部 3D 状态（含跟随），观察者只读；单主机最多 8 个观察者（满员 BUSY 提示）；观察者端跟随位姿逐帧平滑（`ObserverInterpolator`）；UI 不同步。
10. **应用图标**：PICO OS 6 空间桌面分层图标（`icon_3d_layer_0/1.png` + `icon_3d_sdf_0/1.png`）已由 `make_layered_icons.py` 替换默认占位图。
11. **多城市真实高度**：国贸/福田/珠江新城/钱江新城按 OSM `height` 标签保留真实超高层（最高 528 / 599.1 / 600 / 280m；广州塔与广州周大福金融中心按名称补高度）。

## 3. 构建与验证命令

```powershell
$env:JAVA_HOME = "C:\Users\15266\.pico\primer-cli\jdk\jdk-21.0.13.0.2+1"
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
adb uninstall com.gesturemap.spatial
adb install app\build\outputs\apk\debug\app-debug.apk
pico-cli app launch com.gesturemap.spatial
adb logcat -s GestureMap SlotCtr ClippedMap ProcCity
```

- JVM 单测：`MapSyncTest`、`LanCoopProtocolTest`、`LanCoopSessionLoopbackTest`、`MarkerLocatorTest`、`JoystickMappingTest`、`ObserverInterpolatorTest`、`WindowDragTest`、`SlotFormatTest`、`ExampleUnitTest`，共 38 条全部通过。
- 真机回归（**尚未执行**，按要求本轮先不真机测试）：图标显示、拖动防抖、世界方向摇杆、状态面板/说明窗体/POI 卡片、3D 不遮挡 2D、双机联机 1:1 同步与观察者只读、圆形基座与边缘裁剪残影。

## 4. 提交前需补齐的材料

- [ ] 真机复测并记录结果（按上面回归清单，先卸载旧包再安装）
- [ ] 演示视频（建议脚本：开机空间桌面图标 → 双手合十开主界面 → 切换城市/渲染风格/圆形基座 → 学生手势：缩放、世界方向摇杆、整图旋转 → 聚焦地标看 POI 卡片 → 拖动主界面/状态窗体/打开联机说明 → 双机联机：主机操作、观察者只读同步）
- [ ] 截图集（主界面、圆形基座裁剪、夜景/线框、状态窗体、联机说明窗体、POI 卡片、双机联机）
- [ ] 代码仓库整理（当前目录不在 git 管理下；`git init` 后推送前注意忽略 `app/build/`、`tools/mapgen/data/`、`tools/mapgen/out/`、本地代理/密钥；确认无敏感信息）
- [ ] README 顶部与当前实现一致（本轮已更新）
- [ ] Release APK（如需正式签名，由项目负责人提供 keystore 后构建）

## 5. 已知限制

- 平面检测贴桌不做（用户 2026-12-17 决定）。
- 协议版本不兼容时直接丢弃 STATE（需同版本 APK）；观察者上限 8 人（已实现 BUSY 提示）；跟随同步已做逐帧平滑。
- 标识点不持久化（重启后需重新手势定位）；联机双机真机验收待执行。
- 新城市为 OSM 基础挤出（已保留真实超高层高度至 620m，但无手工地标建模/贴图精修）；周边瓦片图集 512（中心 1280）；真实范围外仍为程序化城市（不是真实数据）。
- 3×3 瓦片在跨越瓦片边界的移动中相邻两块都会重建裁剪网格，极限低端性能场景可能仍有卡顿（待真机实测评估）。

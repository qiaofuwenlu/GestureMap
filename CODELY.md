# GestureMap 项目规则（CODELY.md）

> 本文件为项目级全局规则；所有会话/协作者在新增或修改功能前必须遵守。

## 联机同步刚性规则（2026-12-17 用户确立）

GestureMap 是「主机创建 / 观察者搜索加入」的多人联机应用：
- 主机操作 1:1 同步给观察者（含「跟随」），**只同步 3D 内容、不同步 UI**；
- 所有 3D 内容都是「标识点」（`markerRoot`）的子物体，只同步标识点局部坐标下的局部数据；
- **标识点本身不同步**（各端本地手势对齐到现实同一处）；
- 观察者只读，退出联机才恢复操作；观察者的本地 UI/定位标识点/退出联机仍可用。

**任何后续功能的新增或更改，都必须同步开发联机同步内容**（不得出现「单机能用但联机不同步/观察者也能乱操作」的回退）：
1. 影响 3D/地图状态的新字段/新逻辑：必须扩展 `content/MapSnapshot.kt`（`MapSnapshot` + `captureSnapshot/applySnapshot`）、`net/LanCoopProtocol.kt`（STATE 编解码与 `STATE_PAYLOAD_SIZE`，不兼容时递增 `VERSION`）；
2. 新增 3D 实体：必须挂在 `markerRoot → frame` 子树下（`content/GestureMapPage.kt`），UI 不挂入且不进快照；
3. 新增编辑入口：必须同时接入 `MapState.readOnly` 门禁与 `MapWindowHost(canEdit=...)` / 帧循环观察者分支的输入禁用；
4. 同步更新单测（`MapSyncTest` / `LanCoopProtocolTest` / 必要时 `LanCoopSessionLoopbackTest`）并跑 `:app:testDebugUnitTest`；
5. 真机双机回归：主机操作 1:1 同步、观察者不可操作、UI 不同步、退出/断线恢复；
6. 纯本地 UI/提示功能需在文档/变更说明中明确标注「不同步」。

详细设计、协议字段与逐项检查清单见 [`docs/multiplayer-sync.md`](docs/multiplayer-sync.md)。

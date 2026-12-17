# GestureMap 视口裁剪（下一步）设计备忘

## 目标
- 底座（base）固定不动；摇杆只平移「渲染出的地图内容（content）」，比例尺只缩放内容，内容旋转只转内容；
- 内容必须被裁剪在底座（方形 / 圆形）范围内，超出部分不可见（用户 2026-12-17 要求，实物对照 Unity Mask 语义）；
- 显示范围（MAP_RANGE）控制底座长宽/半径；方形/圆形（R_PALM+INDEX 单击）切换底座形状。

## 当前状态（2026-12-17 已落地）
- 场景拆为三层实体（`content/MapState.kt` 的 `MapEntities` + `applyMapTransform`）：
  - `frame`：整图位姿（地图位置 MAP_POS_*、整图旋转 MAP_ROT_*、整图大小 MAP_SCALE、跟随锁定）；
  - `base`：程序生成底座网格（`buildBaseSlabMesh(round)`，MeshModel，PBR 材质），按 `rangeFraction` 缩放 X/Z，按 `circle` 切方形/圆形网格；GLB 自带 BaseSlab 在加载后 `destroy()`；
  - `content`：GLB 地图实体（摇杆 panX/panZ 本地米、内容旋转 contentYaw、比例尺 zoom、地标聚焦都只改它的 Transform）。
- **尚未裁剪**：内容超出底座边缘会外溢（zoomed/panned 时可见）。裁剪层未实现。

## 推荐方案：RawMesh 运行时裁剪（SDK 6.3.4 本地文档已核实）
- 动态网格 API（`com.pico.spatial.core.ecs.resource`）：
  - `RawMeshDescriptorBuilder().use { b -> b.streamLayout(RawMeshStreamLayout(bufferSlot=0, stride=20)) .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.POSITION, MeshVertexAttributeType.FLOAT3, recordByteOffset=0)) .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.UV0, MeshVertexAttributeType.FLOAT2, recordByteOffset=12)) .vertexCount(N).indexCount(M).indexType(MeshIndexSizeType.UNSIGNED_INT).isDynamic(true).boundingBox(BoundingBox(Vector3.ZERO, Vector3(1.5f,0.3f,1.5f))).addSubMesh(0, M, 0, "map").build() }`
  - `RawMesh.create(desc).use { rm -> rm.populateVertexBuffer(0) { buf -> ... }; rm.populateIndicesBuffer { buf -> ... }; MeshResource.createWithRawMesh(rm, "name") }`（RawMesh 被 consume，一 mesh 一 resource；大网格可在 IO 线程创建）
  - 更新：`meshResource.isDynamic()`；`meshResource.updateRawMeshVertexBuffer(bufferSlot) { buf -> ... true }`；`meshResource.updateRawMeshIndicesBuffer { buf -> ... }`（注意是 **Indices**）；writer 在 SDK schedule 线程同步调用，须快、勿 IO；同一 buffer 每帧最多更新一次；ByteBuffer 原生字节序，回调外不可保存；动态 mesh 的 boundingBox 必须覆盖全部运动范围否则被剔除。
  - 容量固定：vertexCount/indexCount 在 descriptor 里定死（索引不足部分填退化索引 0,0,0）。索引 UNSIGNED_SHORT 只寻址 ≤65536 顶点，否则 UNSIGNED_INT。
  - 顶点属性：POSITION FLOAT3 / UV0 FLOAT2 / NORMAL FLOAT3 / COLOR（UBYTE4 normalized 等）；Unlit/PBR 内置材质是否消费 COLOR 文档未确认 → **建议地面+建筑+地标合并到一张图集贴图（地面 1280 底图 + 底部色板条，建筑侧面取色板偏暗色），UV 全走纹理，单一材质**（PhysicallyBasedMaterial 或 UnlitMaterial + setBaseColorTextureParameter(MaterialTextureParameter(tex))）。
  - 材质：`UnlitMaterial.create(BlendingMode.OPAQUE)` / `PhysicallyBasedMaterial.create(BlendingMode.OPAQUE)`，`setBaseColor(Color4)`、`setBaseColorTexture(tex)`、`setMetallic/setRoughness`、`setCullingMode(MaterialCullingMode.NONE)`。
- 裁剪算法（CPU，Kotlin）：
  - 烘焙二进制资源 `assets/maps/lujiazui_mesh.bin`：positions float32[3n]、uvs float32[2n]、indices uint32[3t]（仅 content 几何，不含底座），由 `tools/mapgen/` 新增脚本从现有地图数据生成，同时生成图集 `lujiazui_atlas.jpg`。
  - 视口固定在 base 帧（地图本地坐标，米）：方形 `|u|<=H, |w|<=H` 或圆形 `u²+w²<=R²`（圆形用 64 边形做凸多边形裁剪）；`H = BASE_HALF_X * rangeFraction`（或按底座的 X/Z 半长）。
  - 内容点 p=(x,h,z) → 视口坐标：先绕 Y 转 contentYaw，再减 pan（地图本地米），再乘 zoom；高度 h 乘 zoom。
  - 逐三角形：三顶点全在外→丢弃；全在内→直接输出；跨越边界→对 2D (u,w) 做 Sutherland–Hodgman（对方形 4 平面 / 圆形 64 边凸多边形），插值高度与 UV。
  - 性能：只在参数变化（摇杆推动、缩放、旋转、范围、形状、聚焦）时重建；静止时不更新；可 30Hz 节流。约 2 万三角形，需真机测 `updateRawMeshVertexBuffer` 耗时（日志打点）。
- 备选（未选）：材质 MASKED + opacityThreshold（需 shader 按世界坐标判定遮罩，SDK 无 ShaderGraph 编辑链路）；SceneCapture 渲染到 RenderTexture 再贴带遮罩平面（丢 3D 视差、多一遍渲染）。

## 已核实的其他 SDK 事实
- `Entity.findEntity(name)`、`Entity.destroy(recursively)`、`Entity.addChild(entity)` 可用（GLB 节点名：Ground/Water/BuildingsLow/Mid/High/Glass/Landmark_*/BaseSlab/LujiazuiMap）。
- `MeshResource.createWithMeshModel(MeshModel(positions, triangleIndices, uv0), BoundingBox, name)` 可用于静态程序网格（底座已用）。
- `Node`/材质：手势层编译/运行在 6.3.4 正常；`SlotControlRuntime`/`HandControlsViz` 为本地移植版。


## 已实现（2026-12-17 落地，真机验证）
- 烘焙：`tools/mapgen/bake_clip_mesh.py` → `lujiazui_mesh.bin`（V=54980 I=59322 T=19774，pos/normal/uv/indices）+ `lujiazui_atlas.png`（1280x1408：地面贴图 + 底部 16 格色板，RGBA）。
- 运行时：`content/ClippedMapMesh.kt`（RawMesh 动态网格，stride=36：POSITION@0 FLOAT3 / NORMAL@12 FLOAT3 / UV0@24 FLOAT2 / COLOR@32 UBYTE4 normalized；vmax=64980 顶点、imax=83322 索引 USHORT；方形 4 平面 / 圆形 64 边凸多边形 Sutherland–Hodgman；视口外剔除；每帧仅参数变化时重建，实测更新 1.4–8.6ms）。
  - 变换：`v = pan + zoom·R(yaw)·p`（+ 地标聚焦偏移）；改 `contentYawDeg` 时 `MapState.setContentYaw` 按 `Δyaw` 同步旋转 `panX/panZ`（`v_new = R(Δ)·v_old`），使旋转轴始终为当前基座中心（frame 原点），无论内容平移到哪里；摇杆平移增量仍按视口/world 方向累加。
  - 更新拾取：参数变化重建上传后，下一帧自动用相同参数再补一次上传（`settleRebuilds`；`ProceduralCityMesh` 同思路 `confirmUpload`），避免单次 RawMesh 上传未被渲染线程拾取——修复主界面切圆形后需退出窗口推摇杆才生效、切城首帧空白等问题。
- 场景：`MapEntities.frame`（整图位姿）→ `base`（程序底座，方形/圆形网格按 range 缩放）+ `content`（ClippedMapMesh 实体，恒等变换；顶点已是 frame 本地视口坐标）。
- 真机验证：默认方形全图正确渲染（PBR+图集、地面贴图/建筑色/地标正常）；强制圆形+zoom2.0+range0.5+pan+yaw25° 截图确认圆盘裁剪（kept=2253 clipped=118 dropped=17403）。
- 兜底上限：额外顶点 10000、额外三角形 8000，超出部分该三角形丢弃并计入 dropped（日志可见）。

## RawMesh 踩坑（真机实测，后续务必遵守）
1. **必须显式声明 COLOR 属性**：RawMesh 不声明 COLOR 时顶点色会隐式读到位置字节（color=(x,y,z)）→ 整图出现位置相关彩虹色/黑绿渐变；显式加 `COLOR UBYTE4 isNormalized=true`（白色 0xFFFFFFFF）后彻底修复。
2. **UV0 的 V 与 glTF 相反**：运行时采样 v=0 为图片底部，烘焙时输出 `v' = 1 - v_gltf * (TEX/atlasH)`；色板格同样 `cv = 1 - (TEX+STRIP/2)/atlasH`。不翻转会把建筑/水都采到图集顶部水域。
3. **MaterialTextureSampler 默认三线性（LINEAR_MIPMAP_LINEAR）**：assets 贴图无 mip 链 → 远处采到未初始化 mip 层出现彩虹/黑斑；改 `minFilter = SamplerMinFilter.LINEAR`、`magFilter = LINEAR`、wrap = `CLAMP_TO_EDGE`（配合 `MaterialTextureParameter(tex, sampler)`）。
4. **ByteBuffer 写入前先 `buffer.position(0)` 再 `asFloatBuffer()/asShortBuffer()`**（视图以当前 position 为起点）。
5. 动态 RawMesh 的 `boundingBox` 必须覆盖全部运动范围（含 zoom 最大时的高度），否则被整体剔除；索引容量固定，索引尾部清零为退化索引 (0,0,0)，顶点尾部可不写。
6. `TextureResource.load` 的 PNG RGBA 可用；JPEG 未验证成功；图集用 PNG。

## 2026-12-17 真机问题修复记录（残影 / 圆形基座）
7. **白色顶点色不能用浮点插值**：COLOR 槽用 `Float.fromBits(-1)`（位模式 0xFFFFFFFF，是 NaN）写入交错数组；裁剪新增顶点若对该槽做 `a+(b-a)*t` 会变成规范 NaN `0x7FC00000`（UBYTE4 解为 R=0,G=0,B=192,A=127 的蓝色半透明）→ 边缘裁剪处出现异常色块。修复：插值只做前 8 个 float，第 8 槽统一写回 `WHITE_COLOR_BITS`，追加顶点也强制写回。
8. **索引缓冲必须完整清零并上传**：`updateRawMeshIndicesBuffer` 映射的是跨进程共享内存；只写前缀并依赖历史清零，在共享内存被替换/残留时旧索引会按当前新顶点位置渲染出底座之外的「残影建筑」。修复：每次重建都 `Arrays.fill(outIdx, nIdxOut, imax, 0)` 并整段上传（`ClippedMapMesh` 用 `asIntBuffer`，`ProceduralCityMesh` 用 `asShortBuffer`）；上传失败时把签名置 NaN 下一帧重试。
9. **圆形底座侧壁绕序**：`buildBaseSlabMesh(round=true)` 原侧壁四边形顺序与外法线相反，被背面剔除后从外侧看像镂空；改为 `(top_i, bot_i, bot_j, top_j)` 与方形底座一致。底座拆为方/圆两个实体用 `ModelComponent.isVisible` 切换。
10. **多城市顶点数超 65535**：深圳福田 V=77124；`ClippedMapMesh` 改用 `MeshIndexSizeType.UNSIGNED_INT` + `IntArray` 索引（加载时已按 u32 读取），各城市共用同一套裁剪/绑定盒；`ProceduralCityMesh` 仍为 USHORT（VMAX=64980）。

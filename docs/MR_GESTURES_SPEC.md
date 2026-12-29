# BiliSpace MR 手势交互设计与接入规范

适用 PICO Space Pro、PICO OS 6.x、Spatial SDK BOM 6.3.4。2026-12-23 核查，仓库基线 `f141d03`（应用 0.2.0），目标 v0.3.x。本文只规定设计和验证方法，未改应用、未在头显上复测。

## v1.3.0 接入核对（离线）

下表以 v1.2.0 为起点，按 §4、§5 核对。§2、§3 和 §7 保留原 SDK 调研及验证样例。操作手感与 Stage 合成仍需按 §8 在设备上验证。

| 目标 | v1.2.0 已有 | v1.3.0 实现与回归 |
|---|---|---|
| 共享窗口、卡片、弹层 | 视觉悬停、点击去重 400ms、列表滚动、返回键与焦点仲裁 | 搜索输入占焦时点画面先交还焦点。见 PlayerKeyWindowTest、VisualUiTest |
| 画面与进度条 | 单击播控、中间双击播停、两侧双击 ±10s、横拖按下时刻锚定、进度条绝对定位、左侧亮度遮罩 | 统一至少 12dp 死区、1.5 倍锁轴和斜拖放弃。右侧纵拖控制播放器，取消还原。横拖上滑可撤销，松手至少 1s 才定位。见 PlayerGestureRouterTest、CanvasGesturesTest、AudioLoopControllerTest |
| 临时倍速与反馈 | 播放中长按 420ms 加速、松手恢复、结束后 300ms 屏蔽误触 | 按住上下滑每档 0.25×，实时显示倍速、时间、音量、亮度和取消提示。第二指、失焦、换片、控件销毁清预览。见 CanvasGesturesTest、VisualUiTest |
| 点赞、三连 | 单击与长按进度环、在途互斥、2s 锁 | 系统长按时限，拖出取消，点赞长按及菜单、详情入口都要确认。账号、分 P、播放会话变化失效，提交后回读。见 PlayerFeedbackStateTest、V21CinemaMenuTest |
| 空间影院与伴随栏 | 显式开启 Stage、双手缩放、大小预设、平面伴随栏选集和评论 | 调整模式累计 5% 后预览，松手吸附 80/100/120/140%。播控把手独占平移和 Y 轴转向，限 ±0.40m、±0.25m、±25°，3° 内归零，另有左右 5° 和回中。见 CinemaStageTest、CinemaStagePanelTest、SpatialScreenTest |
| 系统保留及 Tier 2 | 手部、视线追踪属授权实验项 | 两个正式变体只用 Tier 1 目标输入。握拳、翻掌、四指、系统回中和全局手势留给系统 |

## 1. 可以交付什么

| 层次 | PICO 给应用什么 | BiliSpace 的选择 |
|---|---|---|
| Tier 1，共享空间 | 系统完成命中，应用接收点击、拖动、双手缩放和旋转、组合变换、指针序列。双击和长按走 Compose 手势接口 | v0.3.x 先复用卡片点击、双击播停、拖进度条，补画面横拖和长按确认三连。无需新增传感权限 |
| Tier 1，用户主动打开 3D 影院 | 同一套目标手势可操作舞台内实体，不读关节。打开 Stage 会进入 Full Space | 新增舞台后才有幕布缩放、伴随栏移动和转向。保留平面窗口与按钮兜底 |
| Tier 2，全空间且用户授权 | 每手 26 个关节的位姿、捏合和瞄准，可另选原始视线或手柄跟踪 | 点赞、挥手是应用自己识别的候选动作，默认关闭。握拳、翻掌组合先禁用。看视频不依赖授权 |

**优先原则**　用户注视只产生视觉提示。用户捏合、松开或明确确认才修改状态。保留可见按钮，不要求用户学习空中手势。下文标为“建议”的时间、尺寸变化和识别阈值都是首轮试验值，不是厂商保证。

## 2. 本机二进制实证

检查 `$HOME/.gradle/caches/modules-2/files-2.1/com.pico.spatial*/**/6.3.4/**/*.aar`。缓存六包共 2,191 个 class（含内部类），逐包取出 `classes.jar` 跑 `javap -public`，关键类再用 `-v -p` 查注解、Kotlin Metadata 和指令。两个 foundation 必须分开解包。下表组名前缀均为 `com.pico.spatial.`，哈希为 AAR SHA-1 前 12 位。

| 模块 | class | 指纹 | 查到的能力或排除项 |
|---|---:|---|---|
| core:core | 728 | `1b4fe035a1b6` | ECS 的 `CollisionComponent`、`InteractableComponent`、`HoverEffectComponent`。动画 `SkeletonPoseComponent.getJointCount()/getJointTransform(String)` 操作模型，不能取真人手指 |
| foundation:foundation | 58 | `d99c5f498ff6` | 数学及基础设施。`core.applog.StatisticsConstantsKt.F_NAME_SENSE_HAND_TRACKING` 是统计常量，不能据此认定有 Provider |
| sense:sense | 43 | `33075744d08c` | 仅 base、keyboard、mesh、plane、world 和 BuildConfig，管理器为 PICOKeyboard、Mesh、Plane、World 四类 TrackingManager。例 `PlaneTrackingManager.anchorUpdates(): Flow<AnchorUpdate<PlaneAnchor>>`。无 HandTracking、HandJoint、HandPinch、HandPose、Gesture 或眼动 Provider |
| ui:design | 701 | `3cdb150cb11a` | 组件、图标和视觉状态，Hand/Eye 图标不代表追踪 |
| ui:foundation | 442 | `15312427e058` | 6 个空间入口、5 个支持实体目标的 Compose 扩展、Hover、SpatialView、Stage DSL |
| ui:platform | 219 | `f2769a244212` | 窗口和舞台导航、手柄触觉，`StageImmersionManager` 公开读取和监听，无公开写入方法 |
| tracking:tracking（另取） | 78 | `177428ca651c` | hand、eye、controller、hmd、body、motion 等追踪。原缓存没有此包 |

**纠正依赖归属**　缓存中的 `com.pico.spatial:bom:6.3.4` 单列 `com.pico.spatial.tracking:tracking:6.3.4`。从本仓 `settings.gradle` 指定的 [Maven 制品](https://artifact.bytedance.com/repository/Volcengine/com/pico/spatial/tracking/tracking/6.3.4/tracking-6.3.4.aar) 补取到仓库外，本地与仓库 `.sha1` 均为 `177428ca651c392bad0dc2a33bfb181f9a388511`。七份 AAR Manifest 均未声明 uses-permission。应用 `app/build.gradle` 只依赖 core、基础 foundation 和三项 UI，导入 BOM 不会自动引入 tracking。原始追踪的权限取自官方文档与 Provider 状态，不能由空 Manifest 推断免授权。

### 2.1 事件来源和可见性

`com.pico.spatial.ui.foundation.gesture.data.InteractionKind` 的六个枚举由 `InteractionKindKt.toInteractionKind(android.view.SpaceGestureInfo$KIND)` 及同名 `android.view.SpaceInteractionKind` 重载映射。按 [官方 3D 交互表](https://developer.picoxr.com/document/spatial-sdk/basic-interactions-among-3d-entities/) 解读，以下是输入语义，并非每种设备都能产生每种回调。

| Kind | 输入 | 应用行为 |
|---|---|---|
| `GazePinch` | 注视目标后拇指食指捏合 | 松开点击，保持捏合移动可拖动。拿不到持续注视轨迹 |
| `RayBasedPinch` | 射线点选，如手柄射线确认 | 按命中对象复用点击/拖动。枚举不足以识别物理设备、左右手或具体按键 |
| `DirectPinch` | 近距离直接捏取 | 拿住把手移动 |
| `Poke` | 指尖近场直接触碰 | 轻触按钮、滑动列表，不强制捏合 |
| `Pointer` | 通用指针，如鼠标 | 支持常规点击/拖动，保留键盘焦点 |
| `Unknown` | 未知或不匹配 | 仅走普通控件，不触发来源专属动作 |

单手读 `interactionKind`，双手分别读 `leftInteractionKind/rightInteractionKind`。原始空间指针读 `kind`。手柄和鼠标有可见按钮替代双手操作。独立眼动流、手部瞄准射线和手柄原始姿态见 §3，不能从 Hover 推导。

### 2.2 全部空间检测入口

公开包 [com.pico.spatial.ui.foundation.gesture 6.3.4](https://developer.picoxr.com/spatial-api/6.3.4/spatialui/foundation/com.pico.spatial.ui.foundation.gesture/index.html)。下表按 javap 方法参数顺序和 Metadata 参数名还原。均为 `suspend fun PointerInputScope.…`，前两参固定 `context: Context, targetedToEntity: TargetEntity? = null`，返回 Unit。除最后一个业务回调外，开始、结束、取消回调都有空实现。表中箭头后省略的回调返回类型为 Unit。

| 方法 | 后续参数，按顺序 | 回调值 |
|---|---|---|
| `detectSpatialTapGesture` | `onTap(SpatialTapValue)` | `position: Offset3D`、单手来源、`targetEntity: Entity?` |
| `detectSpatialDragGesture` | `onDragStart(Offset3D, SpatialDragValue)`、`onDragEnd(V)`、`onDragCancel(V)`、`onDrag(V)`，V 为 SpatialDragValue | `dragAmount: Offset3D` 每次增量，单位 px，另含单手来源、`inputDevicePose`、目标 |
| `detectSpatialScaleGesture` | `onScaleStart(V)`、`onScaleEnd(V)`、`onScaleCancel(V)`、`onScale(V)`，V 为 SpatialScaleValue | `centroid: NormalizedPoint3D`、`scaleValue: Float` 逐次乘数、双侧来源、目标 |
| `detectSpatialRotateGesture` | `constraintsRotationAxis: RotationAxis3D? = null`、`onRotateStart(V)`、`onRotateEnd(V)`、`onRotateCancel(V)`、`onRotate(V)`，V 为 SpatialRotateValue | 归一化中心、`rotation: Rotation3D`（degree、axis、pivot）、双侧来源、目标 |
| `detectSpatialTransformGesture` | 同上轴参数、`onTransformBegin()`、`onTransformEnd()`、`onTransformCancel()`、`onTransform(SpatialTransformValue)` | 中心、dragAmount、scaleValue、rotation、双侧来源、目标。一次处理组合操作 |
| `detectSpatialPointerEvent` | `onEvent(List<SpatialPointerInfo>) → Boolean` | 按下、移动、抬起。返回 true 消费该批所有指针，只在本层独占时使用 |

`SpatialPointerInfo` 提供 `pointerId, pressed, uptimeMillis, x/y/z, position3D, targetedEntity, kind, inputDevicePose, isDownEvent(), isUpEvent()`。注意此处为 **targetedEntity**，其他 Value 为 **targetEntity**。`InputDevicePose.rawPosition: Offset3D`、`rawRotation: Rotation3D` 属于交互事件。默认 null 可接视图内 2D/3D 事件，限定实体用 `TargetEntity.hit(entity)`、`any(predicate)` 或 `any()`。实体先挂碰撞体和交互组件。

**容易用错的名称**

- 没有独立的 `detectSpatialDoubleTapGesture`、`detectSpatialLongPressGesture`、`detectSpatialManipulateGesture`、`detectSpatialHoverGesture`。组合操控选 Transform。SpatialTap 只收单击。
- 同包 `detectTapGestures(context: Context, targetedToEntity: TargetEntity?, onDoubleTap: ((Offset) -> Unit)? = null, onLongPress: ((Offset) -> Unit)? = null, onPress: suspend PressGestureScope.(Offset) -> Unit = …, onTap: ((Offset) -> Unit)? = null)`。前两参必传，回调为 2D Offset。纯窗口可继续用 AndroidX 同名函数，二者用 import 别名区分。双击间隔、长按时间遵循 Compose ViewConfiguration。
- 同包 `detectDragGestures`、`detectDragGesturesAfterLongPress`、`detectHorizontalDragGestures`、`detectVerticalDragGestures` 前五参依次为可省略的 `onDragStart(Offset), onDragEnd(), onDragCancel()`，再传 `context: Context, targetedToEntity: TargetEntity?`。末参分别为前两者的 `onDrag(PointerInputChange, Offset)`、横向 `onHorizontalDrag(PointerInputChange, Float)`、纵向 `onVerticalDrag(PointerInputChange, Float)`。
- 视觉走 [Modifier.spatialHoverEffect](https://developer.picoxr.com/spatial-api/6.3.4/spatialui/foundation/com.pico.spatial.ui.foundation.hover/spatial-hover-effect.html)，JVM 重载为 `spatialHoverEffect(Modifier, SpatialHoverStyle, boolean)` 和 `spatialHoverEffect(Modifier, Function2<SpatialHoverEffectRootScope, SpatialHoverEffectContext, Unit>)`（省略泛型通配符），可分组 `spatialHoverEffectGroup`、关闭 `disableSpatialHoverEffect`。实体走 `HoverEffectComponent`。共享空间眼手模式只配视觉，不监听注视执行业务。普通指针 Enter/Move 仅作增强。

## 3. 原始追踪和权限边界

### 3.1 Hand 的实际接口

包 `com.pico.spatial.tracking.hand`，Provider 接口在上级 `com.pico.spatial.tracking`。以下为 javap 的业务方法，缩短包名，省略桥接、默认参数合成方法、Object 方法和接收系统 adapter 的构造器。位姿用 `com.pico.spatial.core.math.Vector3` 和 `Quat`。

```text
HandTrackingProvider() implements DataProvider<HandTrackingData>
  DataProvider$StartResult start()
  void stop()
  void addListener(DataProvider$DataListener<HandTrackingData>)
  void removeListener(DataProvider$DataListener<HandTrackingData>)
  DataProvider$State getState()
  DataProvider$SupportState getSupportState()
  HandTrackingData getLatestData()
  kotlinx.coroutines.flow.SharedFlow<HandTrackingData> getDataFlow()
DataProvider$DataListener<T>
  void onProvideData(T)
HandTrackingData(HandPose, HandPose, long, HandPinch, HandPinch, HandAim, HandAim)
  HandPose getLeft() / getRight()
  HandPinch getLeftPinch() / getRightPinch()
  HandAim getLeftAim() / getRightAim()
  long getTimestamp$tracking_release()
HandPose(List<HandJoint>)
  List<HandJoint> getHandJoints()
  HandJoint joint(HandJoint$Index)
  HandJoint get(HandJoint$Index)
HandJoint(Vector3, Quat, HandJoint$Index)
  Vector3 getPosition()
  Quat getRotation()
  HandJoint$Index getIndex()
HandPinch(PinchPose, float, boolean)
  PinchPose getPinchPose()
  float getPinchValue()
  boolean isReady()
HandAim(AimPose, float, boolean)
  AimPose getAimPose()
  float getAimValue()
  boolean isReady()
PinchPose(Vector3, Quat) / AimPose(Vector3, Quat)
  Vector3 getPosition()
  Quat getRotation()
```

`HandJoint.Index` 恰好 26 项。下表序位按枚举声明排列，接入时按 index 匹配，不硬编码数组位置。

| 序位 | 枚举生成规则 | 数量 |
|---|---|---:|
| 0–1 | `PALM`、`WRIST` | 2 |
| 2–5 | `THUMB_` 加 `METACARPAL / PROXIMAL / DISTAL / TIP` | 4 |
| 6–10、11–15、16–20、21–25 | 依次为 `INDEX_ / MIDDLE_ / RING_ / LITTLE_`，各加 `METACARPAL / PROXIMAL / INTERMEDIATE / DISTAL / TIP` | 20 |

- 左右 HandPose、Pinch、Aim 独立可空。先判空，再看对应 `isReady`。`pinchValue` 从 0 到 1，`aimPose` 给出瞄准射线起点和方向所需的旋转，`aimValue` 为激活程度。不能把 ready 当成已捏下，也不能把 Aim 当眼动。[PICO 手部追踪](https://developer.picoxr.com/document/spatial-sdk/hand-tracking/)
- `HandPose.joint` 的字节码在缺失时抛 `NoSuchElementException`。使用 `handJoints.firstOrNull { it.index == … }` 做缺点保护。手部时间戳 getter 带模块后缀，不依赖它作为 Kotlin 公开 API，应用在收帧时采单调时钟。
- 未见 ThumbUp、Fist、Wave 等语义分类或关节置信度 getter。不能把自定义识别阈值写成 SDK 支持的手势名。

### 3.2 权限和生命周期

**Tier 1** 保持 `app/src/main/AndroidManifest.xml` 原状。现有两项网络权限、可选头部跟踪 feature 与实验 API 元数据均不等于手眼授权。目标输入不加相机、麦克风、空间扫描、手部或眼动权限。

**Tier 2** 只在实验变体的 Gradle dependencies 中追加 `implementation 'com.pico.spatial.tracking:tracking'`（沿用 BOM），在该变体 manifest 根下声明第一行。第二行仅供单独立项的视线实验，点赞和挥手用不到。

```xml
<uses-permission android:name="com.picovr.permission.HAND_TRACKING" />
<!-- 独立眼动功能才声明
<uses-permission android:name="com.picovr.permission.EYE_TRACKING" />
-->
```

1. 用户主动选择“3D 影院”并打开“实验手势”，确认 Stage 已前台、处于 Full Space。解释用途，在 Activity 用 `checkSelfPermission` 和 `ActivityResultContracts.RequestPermission()` 申请手部权限。拒绝、撤权、设备不支持均退回 Tier 1，不循环弹窗。
2. 每个活跃 Stage 一个 Provider。`start()` 返回 `SUCCESS` 或 `PENDING`。状态有 `CREATED / STARTED / STOPPED / PENDING / UNKNOWN`，仅 STARTED 接受新帧。PENDING 可自动恢复，检查 `supportState` 的 `NONE / SUPPORTED / DEVICE_NOT_SUPPORTED / NOT_IN_FULL_SPACE / WITHOUT_PERMISSION / UNKNOWN`，未就绪时清空候选、提示原因，不重复 start。[DataProvider 生命周期](https://developer.picoxr.com/document/spatial-sdk/instructions-on-data-provider/)
3. Flow、latestData、Listener 三选一。用户关闭、失焦、暂停或退出时取消采集，Listener 方案移除同一监听器，在 finally 执行 stop。重新进入先复核授权，丢弃旧帧。关节、视线和射线只在内存处理，不写日志或上传。
4. [原始眼动](https://developer.picoxr.com/document/spatial-sdk/eye-tracking/) 另需 Full Space 和眼动运行时授权。`eye.EyeTrackingProvider.getLatestData(): EyeTrackingData`，`getEyePose(): EyePose` 提供 position、rotation，`getTimestamp(): long`。不为高亮申请。
5. [原始手柄](https://developer.picoxr.com/document/spatial-sdk/controller-tracking/) 仅 Full Space。`controller.ControllerTrackingProvider.getLatestData(): ControllerTrackingData` 给左右 ControllerPose，`addControllerActionListener(ControllerActionListener)`、`removeControllerActionListener(ControllerActionListener)` 配对，`onControllerAction(ControllerActionData)` 可读扳机、握把、摇杆、按键。普通手柄射线无需接入此流。未从本版证据确认独立手柄权限串，不猜填。

## 4. 系统红线与人机规范

通过 `bytedcli --json insearch query` 限飞书文档，检索“PICO OS 6 系统手势”“PICO Space Pro 手势”“PICO 眼手交互”“PICO Spatial SDK 手势”“PICO 捏合 翻掌”等，再用 `insearch get` 查正文。下列链接仅供有权读者复核，文档标题和章节可用于再次检索。

| 证据级别 | 已知动作与出处 | BiliSpace 禁止或限制 |
|---|---|---|
| Space Pro 已确认 | PICO OS 6.4 系统使用指引：看手后出现 Home 图标，轻捏该按钮打开资源库；导航栏也提供任务与控制中心入口 | 不做掌上 Home 仿制或全局捏合拦截，不在系统界面上消费事件。应用目标上的普通捏合仍可用 |
| 已确认的系统入口 | PICO OS 6.4 系统快捷键：右手柄截屏键短按/长按，头戴自定义键与音量加短按/长按，左侧自定义键连按四次校准 | 不截获按键、系统菜单、回中、校准、截录屏、系统窗口边框或控制栏。Stage 左 Y/右 B 可能映射 Android 返回，按正常返回顺序关闭弹层或退出，禁止映射为切 P |
| 兼容性避让 | [PICO XR Check](https://developer.picoxr.com/document/distribute/functional-requirement-checklist-for-official-apps/) 测试项列出握拳后松开唤出 Home/快捷菜单、四指并拢维持回中。该清单没有证明所有 Space Pro 6.x 固件均沿用同一触发式 | 禁止握拳静音和四指并拢快捷键。系统操作与应用动作冲突时，应用取消 |
| 尚未核实为统一系统映射 | 未查到所有 6.x 都用“翻掌”“捏合再翻转”唤菜单或裸手截图的依据，也没有完整固件保留表 | 翻掌、捏合翻转、手靠脸及掌心浮标区域列为产品禁用区。不得宣称这些一定截屏或一定安全。保留显式菜单与静音按钮 |

共享空间下的眼动 Hover 高亮由系统统一处理。[PICO Design 原则](https://developer.picoxr.com/zh/document/spatial-design/pico-design-guidelines/) 强调抑制眼跳干扰、近远输入平等、避免大画面剧烈移动。沿用 [本仓 UI 规范 §3](SPATIAL_UI_DESIGN.md) 的普通目标 ≥60dp、Chip ≥56dp、危险动作间隔 ≥24dp、进度条热区 52dp。180ms 提示只在确实收到普通 hover 时显示，不能保证眼动触发。悬停不响不振，确认才给一次轻反馈。看向封面永不自动播放。

## 5. Tier 1 页面映射与事件仲裁

下文源码路径相对 `app/src/main/java/dev/lethewind/bilispace/`。按“已接入 → 小改 → 新宿主”排期。新增阈值均为建议，使用单调时钟，px 与 dp 经 Density 换算。

| 区域 | 输入与结果 | 代码位置与约束 |
|---|---|---|
| 浏览页 | 看向卡片高亮，轻捏松开进入视频。近场点、手柄点等价。捏住纵拖滚动，滚动不打开卡片 | 已有 `ui/MainBrowseWindow.kt:1154–1198` 的 LazyVerticalGrid、VideoCardTile、onOpen。`ui/BiliSpatialTheme.kt:485–497` 的 biliClickable。保留列表滚动仲裁，连续打开同一卡片去重 400ms |
| 搜索、登录、设置 | 点选输入框调系统键盘。弹层外点击只关闭首层，弹层内空白不穿透 | 焦点、键盘与弹层期间暂停画面和骨骼快捷动作。不要对全窗口加“捏合返回” |
| 播放画面 | 单击先关浮层，否则显隐播控。双击播放/暂停一次，双击不再执行单击 | 已有 `ui/PlayerCinemaWindow.kt:219–228,301–308` 的 AndroidX detectTapGestures 与 `actions.togglePlayPause()`。保留同一检测器区分单双击 |
| 进度条 | 点选绝对时间，拖动显示时间与已有预览，释放才 seek。浮层、控制条优先 | 已有 `CinemaScrubber:832,880–930`。使用 `x / width` 限制到 0…1，未知时长或不可 seek 时禁用 |
| 画面空白横拖 | 左退右进。按下快照为 t₀，目标 ms = clamp(t₀ + Δx/W × min(120000, durationMs), 0, durationMs) | 新增 `ui/PlayerGestureRouter.kt`，W 是画面宽 px，Δx 为累计 px。居中显示有符号秒数与目标时间。松手且变化 ≥1s 才调用一次 `actions.seekTo`，取消零提交 |
| 画面左右侧纵拖 | 起点在左 30% 调应用内画面明暗，右 30% 调播放器音量，中间不接。上增下减 | 新增归一化调节量 `-Δy / (0.7 × H)`，H 为画面高。音量 clamp 到 0…1，明暗用视频上方、字幕下方的黑色遮罩 alpha 0…0.45，向上减 alpha。显示百分比，取消恢复快照。需为 `player/BiliMediaPlayerController.kt` 增加播放器音量接口。禁止改系统亮度、全局音量或混用影院调暗 |
| 点赞按钮 | 单击按现有逻辑点赞/取消。长按显示“一键三连”确认窗，明确点赞、投币、收藏。再点确认才提交 | 替换同一按钮的点击识别，保留语义和短按。用 onLongPress 系统时限，按压期间显示进度环，拖出取消。核对登录、视频、在途请求，确认锁 2s，失败允许主动重试。仅调用 `actions.tripleAction()`，不依次 toggle |
| 伴随栏 | 点按钮开关，点分 P 选集，评论区纵向滚动。平面模式不接整栏拖转 | `PlayerCinemaWindow.kt:1195–1230` 和 `state/BiliSpaceController.kt:279,415–423`，复用 toggleCompanion、selectPart |
| 3D 影院 | 点“进入影院”，显式开启“调整布局”后双手捏合缩放，拖动或旋转专用把手。完成、回中、退出均有按钮 | 新 Stage 见下节。非调整模式不在画面上常驻双手识别器 |

**提交约束**　`state/BiliSpaceController.kt:447–506` 使用共享的 relation 在途标志并可能等候异步刷新，`api/BiliApiClient.kt:312` 已有 tripleVideo。确认窗和手势候选均绑定 `bvid + 分P + 账号 + 播放会话`。等待刷新后、发请求前再次检查同一视频，切片或换账号即作废。成功以后端回读为准，不在取消或超时后自动重发投币。点赞类命令与播放命令分开去重。

### 5.1 每次输入只有一个提交者

1. 命中优先级为系统 → 模态框/键盘 → 按钮/进度条/列表 → 调整把手 → 空白画面 → Tier 2。优先通过布局分区，按下绑定目标和会话，移动跨区不换命令。
2. 画面保留 Tap 检测，在另一个 `pointerInput` 中用 `awaitEachGesture` 观察第一指。累计位移超过 `max(viewConfiguration.touchSlop, 12.dp.toPx())` 且主轴 ≥ 次轴 1.5 倍才锁轴。锁定后消费变化、撤销点按并保持播控可见。斜向超过两倍阈值仍不明确则本轮不提交。侧边分区只限制纵向，横向全宽可用。
3. 双手只在调整模式指定区域开始。第二指到来先取消单手预览，禁止把双手释放识别为单击。发生拖动、双手结束或取消后，相同区域屏蔽残余 tap 300ms。不要在同一协程顺序调用多个常驻 detector。
4. 状态按 空闲 → 候选 → 锁定 → 预览 → 提交或回滚 → 冷却 转移。系统抢焦、指针取消、宿主切换、媒体变化和协程销毁均走幂等 cancel，清预览、还原快照、解除占用。用 `rememberUpdatedState` 读取最新回调，以会话和目标为 key，播放进度更新不重启检测。普通控件保留无障碍点击。

### 5.2 3D 影院 Stage

现状 `BiliSpaceApp.kt:201,236–265` 是默认窗口加独立 `Form.Planar` 窗口，`CinemaDimming` 和 `player/StageDimming.kt` 负责环境调暗。`player/BiliMediaPlayerController.kt:211–264` 绑定 TextureView。改变原窗口大小、调暗环境、控制舞台实体是三个不同操作。

- 保留默认窗口，在 `BiliSpaceApp.launch { … }` 同级注册 `Stage(id = "cinema", immersion = Immersion.Default) { … }`。用户点击后在协程调用 `ctx.openStage("cinema", StageStyle.Mixed)`。处理 `OpenStageResult.Allowed / NotAllowed / Error`。仅就绪后转交画面，失败保留原窗口。Mixed 是环境样式，打开 Stage 已切至 Full Space，关闭 `closeStage()` 回共享空间。[声明](https://developer.picoxr.com/document/spatial-sdk/register-stages/)与[空间状态](https://developer.picoxr.com/document/spatial-sdk/learn-about-spatial-containers-and-space-states/)
- 拟增 `ui/CinemaStage.kt`。先在 SpatialView 建 16∶9 测试幕、侧栏把手和独立退出按钮。实体设 CollisionComponent、InteractableComponent，按 `TargetEntity.hit` 分目标。先用测试卡验证布局，再验证 AttachmentPanel 内 BiliVideoSurface 的 TextureView 合成、遮挡和首帧。保留同一播放引擎，旧宿主 detach 后新宿主 attach。若不能正确显示，回原窗口和播放位置，不交付黑屏影院。
- **幕布** 以初始宽度为 1，固定中心和宽高比，双手 Scale 逐帧乘有限正增量。相对起点变化 <5% 忽略，预览总宽限制 0.8–1.4 倍。松开吸附最近档 0.8/1.0/1.2/1.4，取消回原档。按钮 ± 一档。未明确进入调整模式不能自动进入/退出影院，也不对普通片源做立体转换。
- **伴随栏** 单手 Drag 仅移动专用标题把手。将增量 px 按当前空间换算率转米，UI 向下的 y 取反，再转换到父坐标。初版锁深度，水平/垂直偏移建议限制 ±0.40/±0.25m，始终让回中入口可达。独立旋转把手用双手 Rotate，`constraintsRotationAxis = RotationAxis3D.Y`，累计旋转后限制偏航 ±25°，3° 内吸附正向。单手替代用左右各 5° 按钮。若改为同一把手，独占 Transform，忽略缩放分量，禁叠加 Drag/Rotate。
- 仅更新目标的 TransformComponent 或面板局部布局，旋转按轴与四元数组合，避免把 degree 当弧度。提交时保存本场布局，离开/取消恢复，切换模式不自动移动用户视点。

## 6. Tier 2 实验规则

仅在全空间、明确授权且开启功能后，点“手势控制”武装 5s，显示可用动作和倒计时，识别一次即退出。首版只采单手，第二只手参与、正在捏合、目标 UI 已占用、丢关键点或帧间隔 >100ms 时清候选。捏合有 ready 数据时建议 ≥0.90 排他、≤0.65 解除，未知数据不能单独证明已松开。手势停止后保持中立 300ms 才能重入。所有阈值待测。

| 动作 | 建议判定 | 反馈、冷却和否决条件 |
|---|---|---|
| 👍 点赞 | 在舞台坐标系，以每指近节到指尖直线距离除以同段骨链长度衡量伸直度。四指均 <0.65，拇指从掌骨起算 >0.85，拇指方向与上方夹角 <30°，稳定 700ms | 先显示点赞进度环，完成弹确认。仅未点赞且关系已加载时执行一次点赞，已赞提示即可，冷却 3s。不能直接反复调用 toggleLike，需在请求处复核当前状态 |
| 挥手切 P | 仅在选集模式，手指自然张开分离，掌心不朝自己。按舞台画面右向定义正 x，250–600ms 内掌心横移 ≥18cm，竖向和深度变化各 <6cm，至少 80% 位移同向 | 左挥下一 P，右挥上一 P，显示目标标题，确认后 selectPart，冷却 2s。首尾不循环。单 P 仅在连续播放队列明确时提示下一条，确认后 openVideo |
| 握拳/嘘声静音 | 禁用。握拳涉及 Home 兼容，只有手关节无法证实食指靠唇，也不采脸或麦克风 | 保留显式静音键，新增播放器局部音量与恢复值后接入。不得误触系统静音 |
| 翻掌呼出菜单、捏合翻转 | 禁用。与看手呼出系统入口难分离，缺少跨固件保留表 | 单击画面呼出播控。不得在失焦、系统层出现时继续手势 |

归一化前拒绝零长度、非有限值和坐标跳变。切 P 和点赞用单调时间窗，不能依赖固定帧率。只统计匿名的候选数、取消原因、确认次数、误触和耗时分桶，关闭功能立即停止采集。


## 7. 最小原型路径

下面是三个分文件的接入片段。先用纯函数和测试卡，最后单独验证手部权限。不增加生产代码。

### 7.1 播放页

拟放在 `ui/PlayerGestureRouter.kt`。只在锁定横轴、当前视频可 seek 时更新预览。每轮结束取一次 seekCommit 的非空结果调 `actions.seekTo`，立即清空预览，异常时传 cancelled = true。

```kotlin
fun seekPreview(startMs: Long, durationMs: Long, dxPx: Float, widthPx: Int): Long? {
    if (durationMs <= 0 || widthPx <= 0 || !dxPx.isFinite()) return null
    val span = minOf(durationMs, 120_000L)
    return (startMs + dxPx.toDouble() / widthPx * span)
        .coerceIn(0.0, durationMs.toDouble()).toLong()
}

fun seekCommit(startMs: Long, previewMs: Long?, cancelled: Boolean): Long? =
    previewMs?.takeIf { !cancelled && kotlin.math.abs(it - startMs) >= 1_000L }
```

### 7.2 舞台

拟放在 `ui/CinemaStage.kt`，从现有 launch 调用 registerCinema。以下空内容是注册占位，填入测试幕 SpatialView 后再允许进入。在 SpatialView 上调用 stageScale，传稳定的 TargetEntity 和回调。宿主进入操作前快照原尺寸，preview 用原尺寸乘相对比例再按 §5.2 限幅，finish(true) 吸附并提交，false 恢复。没有新 preview 时保持原尺寸，结束两种情况均启动防连点计时。

```kotlin
import com.pico.spatial.ui.platform.containers.openStage
import com.pico.spatial.ui.platform.containers.closeStage
import com.pico.spatial.ui.platform.containers.StageStyle
import android.content.Context
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import com.pico.spatial.ui.foundation.gesture.*
import com.pico.spatial.ui.foundation.dsl.*

suspend fun enter(ctx: Context) = ctx.openStage("cinema", StageStyle.Mixed)
suspend fun leave() = closeStage()

fun SpatialAppScope.registerCinema() {
    Stage(id = "cinema", immersion = Immersion.Default) { }
}

fun Modifier.stageScale(ctx: Context, target: TargetEntity,
    preview: (Float) -> Unit, finish: (Boolean) -> Unit) =
    pointerInput(ctx, target) {
        var active = false
        var ratio = 1f
        fun end(commit: Boolean) {
            if (!active) return
            active = false
            finish(commit)
        }
        try {
            detectSpatialScaleGesture(ctx, target,
                onScaleStart = { ratio = 1f; active = true },
                onScaleEnd = { end(true) },
                onScaleCancel = { end(false) }
            ) { v ->
                val d = v.scaleValue
                if (active && d.isFinite() && d > 0f) {
                    ratio = (ratio * d).coerceIn(0.5f, 2f)
                    preview(ratio)
                }
            }
        } finally { end(false) }
    }
```

### 7.3 手部数据

拟放在实验变体 `gesture/HandSession.kt`。由宿主按 §3.2 完成授权并管理协程，传入 HandTrackingProvider()。这里只验证右食指末端能否读取，分类器要接收完整帧并处理缺失、超时和 PENDING，不能把最后一次有效位置持续当作当前手势。

```kotlin
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.hand.*

suspend fun track(p: HandTrackingProvider, sample: (HandJoint) -> Unit) {
    try {
        p.start()
        p.dataFlow.collect { frame ->
            if (p.state == DataProvider.State.STARTED) {
                frame.right?.handJoints?.firstOrNull {
                    it.index == HandJoint.Index.INDEX_TIP
                }?.let(sample)
            }
        }
    } finally { p.stop() }
}
```

## 8. 工程参照与验收

### 8.1 已验证与待验证范围

- **已做静态验证**　六个缓存包和另取的 tracking 共 2,269 个 class。检查公开签名、Kotlin 参数名、可空性、枚举、Manifest。用本机 Kotlin 2.4.21、JDK 21、Android 37 和缓存依赖做了六个空间入口、五个手势扩展的调用编译检查。将 §7 三段原样提取到仓库外分别作为 Kotlin 文件，启用同版 Compose 编译插件联合编译通过。纯函数 11 项断言通过，覆盖长短视频比例、首尾、无时长、零宽、非有限值、取消、微动、恰好 1s 和无预览。
- **未做运行时验证**　未构建或改动应用，未在真机测识别率、各输入源枚举、Stage 视频合成或系统手势在不同固件上的表现。下表为提测要求，不能据此标记已上线。

| 真机用例 | 通过条件 |
|---|---|
| 浏览页与播控，分别以眼手、近触、手柄点/拖各 20 次 | 一次操作至多一次命令。滚动不打开卡片，双击不闪播控，没收到 Hover 仍可使用。记录设备、系统版本和实际 kind |
| 横拖、侧边纵拖、斜拖、切片中断、弹层遮挡 | 每轮最多一次 seek，取消零提交，音量明暗可恢复，列表和伴随栏不串到视频 |
| 长按、无登录、重复确认、网络失败、账号切换 | 未确认零写入，已确认至多一次，请求不会落到新视频或新账号。用模拟服务验收投币 |
| Stage 打开被拒、左右手先后松开、越界拖动、回中、退出 | 原播放可恢复，缩放后无残余点击，位置有限，退出无黑屏、重复声音或残留采集 |
| 在浏览、播放、舞台中分别触发 Home、菜单、回中、系统截图、系统返回 | 系统功能可用，应用命令为零。若固件上的动作未核实，保持对应实验关闭 |
| 拒绝/撤权、遮挡、掉帧、双手交叉、自然聊天和吃东西 | Tier 1 始终可用。实验先做只提示的观察版，建议 ≥10 人、每动作每人 20 次，分坐姿/半躺、左右手和光照记录。有效命中 ≥95%，另测累计 ≥10 人小时自然观看，误候选 ≤1 次/人小时，未经确认写入及系统冲突均为零才考虑放量 |

### 8.3 可复核的 javap 证据

以下行直接取自本机 javap，空间方法在各自的 `Spatial…DetectorKt`。JVM 方法首参为接收者，末参 Continuation 对应 suspend，Kotlin 代码按 §2.2 调用。


```text
  public static final java.lang.Object detectSpatialDragGesture(androidx.compose.ui.input.pointer.PointerInputScope, android.content.Context, com.pico.spatial.ui.foundation.gesture.TargetEntity, kotlin.jvm.functions.Function2<? super com.pico.spatial.ui.geometry.Offset3D, ? super com.pico.spatial.ui.foundation.gesture.SpatialDragValue, kotlin.Unit>, kotlin.jvm.functions.Function1<? super com.pico.spatial.ui.foundation.gesture.SpatialDragValue, kotlin.Unit>, kotlin.jvm.functions.Function1<? super com.pico.spatial.ui.foundation.gesture.SpatialDragValue, kotlin.Unit>, kotlin.jvm.functions.Function1<? super com.pico.spatial.ui.foundation.gesture.SpatialDragValue, kotlin.Unit>, kotlin.coroutines.Continuation<? super kotlin.Unit>);
  public static final java.lang.Object detectSpatialPointerEvent(androidx.compose.ui.input.pointer.PointerInputScope, android.content.Context, com.pico.spatial.ui.foundation.gesture.TargetEntity, kotlin.jvm.functions.Function1<? super java.util.List<com.pico.spatial.ui.foundation.gesture.SpatialPointerInfo>, java.lang.Boolean>, kotlin.coroutines.Continuation<? super kotlin.Unit>);
  public static final java.lang.Object detectSpatialRotateGesture(androidx.compose.ui.input.pointer.PointerInputScope, android.content.Context, com.pico.spatial.ui.foundation.gesture.TargetEntity, com.pico.spatial.ui.foundation.geometry.RotationAxis3D, kotlin.jvm.functions.Function1<? super com.pico.spatial.ui.foundation.gesture.SpatialRotateValue, kotlin.Unit>, kotlin.jvm.functions.Function1<? super com.pico.spatial.ui.foundation.gesture.SpatialRotateValue, kotlin.Unit>, kotlin.jvm.functions.Function1<? super com.pico.spatial.ui.foundation.gesture.SpatialRotateValue, kotlin.Unit>, kotlin.jvm.functions.Function1<? super com.pico.spatial.ui.foundation.gesture.SpatialRotateValue, kotlin.Unit>, kotlin.coroutines.Continuation<? super kotlin.Unit>);
  public static final java.lang.Object detectSpatialScaleGesture(androidx.compose.ui.input.pointer.PointerInputScope, android.content.Context, com.pico.spatial.ui.foundation.gesture.TargetEntity, kotlin.jvm.functions.Function1<? super com.pico.spatial.ui.foundation.gesture.SpatialScaleValue, kotlin.Unit>, kotlin.jvm.functions.Function1<? super com.pico.spatial.ui.foundation.gesture.SpatialScaleValue, kotlin.Unit>, kotlin.jvm.functions.Function1<? super com.pico.spatial.ui.foundation.gesture.SpatialScaleValue, kotlin.Unit>, kotlin.jvm.functions.Function1<? super com.pico.spatial.ui.foundation.gesture.SpatialScaleValue, kotlin.Unit>, kotlin.coroutines.Continuation<? super kotlin.Unit>);
  public static final java.lang.Object detectSpatialTapGesture(androidx.compose.ui.input.pointer.PointerInputScope, android.content.Context, com.pico.spatial.ui.foundation.gesture.TargetEntity, kotlin.jvm.functions.Function1<? super com.pico.spatial.ui.foundation.gesture.SpatialTapValue, kotlin.Unit>, kotlin.coroutines.Continuation<? super kotlin.Unit>);
  public static final java.lang.Object detectSpatialTransformGesture(androidx.compose.ui.input.pointer.PointerInputScope, android.content.Context, com.pico.spatial.ui.foundation.gesture.TargetEntity, com.pico.spatial.ui.foundation.geometry.RotationAxis3D, kotlin.jvm.functions.Function0<kotlin.Unit>, kotlin.jvm.functions.Function0<kotlin.Unit>, kotlin.jvm.functions.Function0<kotlin.Unit>, kotlin.jvm.functions.Function1<? super com.pico.spatial.ui.foundation.gesture.SpatialTransformValue, kotlin.Unit>, kotlin.coroutines.Continuation<? super kotlin.Unit>);
  public final com.pico.spatial.tracking.hand.HandJoint joint(com.pico.spatial.tracking.hand.HandJoint$Index);
  public final com.pico.spatial.tracking.hand.HandPinch getRightPinch();
  public final com.pico.spatial.tracking.hand.HandAim getRightAim();
  public kotlinx.coroutines.flow.SharedFlow<com.pico.spatial.tracking.hand.HandTrackingData> getDataFlow();
```

复查命令使用 Bash。输出留在系统临时目录，最后一段从项目 Maven 源复取 tracking。

```bash
set -euo pipefail
tmp=$(mktemp -d /tmp/bilispace-gestures.XXXXXXXX)
cd "$tmp"
cache="$HOME/.gradle/caches/modules-2/files-2.1"
inspect_aar() {
  local key=$1 file=$2
  unzip -p "$file" AndroidManifest.xml > "$key.xml"
  unzip -p "$file" classes.jar > "$key.jar"
  unzip -Z1 "$key.jar" | sed -n 's/\.class$//p' | tr '/' '.' > "$key.names"
  xargs -n 200 javap -classpath "$key.jar" -public < "$key.names" > "$key.api"
}
while read -r file; do
  key=$(sed -E 's#.*com.pico.spatial.([^/]+)/([^/]+)/.*#\1-\2#' <<< "$file")
  inspect_aar "$key" "$file"
done < <(find "$cache"/com.pico.spatial* -path '*/6.3.4/*/*.aar' | sort)
base=https://artifact.bytedance.com/repository/Volcengine
curl -fsSL "$base/com/pico/spatial/tracking/tracking/6.3.4/tracking-6.3.4.aar" -o tracking.aar
echo '177428ca651c392bad0dc2a33bfb181f9a388511  tracking.aar' | sha1sum -c -
inspect_aar tracking tracking.aar
wc -l *.names
grep -E ' detectSpatial[A-Za-z]+\(' ui-foundation.api
grep -c 'HandJoint\$Index [A-Z_]*;' tracking.api
javap -v -p -classpath tracking.jar com.pico.spatial.tracking.hand.{HandPose,HandTrackingData}
javap -v -p -classpath ui-foundation.jar com.pico.spatial.ui.foundation.gesture.{SpatialDragGestureDetectorKt,data.InteractionKindKt}
```

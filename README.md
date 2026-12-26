# BiliSpace（哔哩空间）

为 **PICO Space Pro（PICO OS 6.4+）** 打造的原生混合现实（MR）哔哩哔哩客户端，采用 Jetpack Compose、Media3（ExoPlayer）与 PICO Spatial SDK 构建。

## v1.1.0 真机亮点

- **「摊开看」画面墙与中文口语问句搜帧**　播放时按键盘 `G`，或在「更多功能 → 常用」里选「摊开看」。输入「他在哪讲了反射？」或「续航怎么样」，点击高亮卡片就能从那句话开始播放。打开「只看命中」可以逐段比较。没有字幕时仍可搜章节标题，没有缩略图时可按时间选段。
- **躺平听播与黑胶唱片架**　在「我的 → 收藏夹」切到「黑胶架」，选中唱片后可直接观看或躺平听播。播放中按键盘 `A` 也能切换。暗场唱盘显示当前和下一句字幕，支持前后跳 15 秒、倍速、睡眠定时和随手记一句。点「恢复看画面」从当前进度继续看。
- **跨分 P 字幕时间轴笔记**　在详情栏打开「笔记 → 字幕时间轴」，逐句摘录或用「记一句」添加备注。没有字幕也能标记时间点。笔记保存在本机，点选另一分 P 的笔记会自动切集并定位。「导出 MD」将本视频的笔记按分 P 和时间排序，连同视频链接一起复制为 Markdown。
- **影院返航与窄窗控制栏**　系统返回和手柄 `B` 每次退一层。影院里先收起清晰度等浮层，再退出巨幕回到播放器。听播时也可以打开画面墙，按返回后继续听。分屏后控制栏优先保留播放、清晰度、倍速、弹幕和「更多功能」。

### PICO Space Pro 原生 XR 实拍

| 摊开看 · 搜「他在哪讲了反射」 | 收藏夹 · 选一张黑胶唱片 | 躺平听播 · 暗场字幕与定时 |
| --- | --- | --- |
| [![画面墙只显示命中的 26 个片段](docs/images/02_storyboard_search_xr.jpg)](docs/images/02_storyboard_search_xr.jpg) | [![黑胶架上选中唱片后可直接观看或躺平听播](docs/images/01_vinyl_shelf_xr.jpg)](docs/images/01_vinyl_shelf_xr.jpg) | [![暗场唱盘旁显示当前和下一句字幕，下方可设置睡眠定时](docs/images/03_ambient_audio_xr.jpg)](docs/images/03_ambient_audio_xr.jpg) |

## 双安装变体

BiliSpace 提供两个可同机并存的构建变体，按需选择：

| 变体 | 包名 | 最低系统 | 形态与特色 |
|---|---|---|---|
| **哔哩空间（原生空间版）** | `dev.lethewind.bilispace` | Android 15 (API 35) | 基于 PICO Spatial SDK 6.3.4，支持原生双窗口、独立伴随详情子窗与弧形巨幕 3D 影院 Stage（双手捏合无级缩放、极夜/星河/现实氛围切换） |
| **哔哩空间 3D 版（兼容版）** | `dev.lethewind.bilispace.compat3d` | Android 12L (API 32) | 纯 Android 兼容窗口，不含空间元数据，支持 PICO OS 6.4 底部菜单官方实时转 3D，内置视口自适应逻辑密度归一化还原四列桌面比例 |

## 核心特性

- **空间玻璃态设计 & 多尺寸自适应**：深邃极夜（Obsidian Dark）与云白轻透（Cloud Light）双主题，支持随系统切换；统一 `BiliWindowClass` 响应式断点（Compact / Medium / Expanded & Short / Standard），宽屏设置页自动升级双栏独立滚动，动态拖拽窗口无损保持草稿与列表状态。
- **全链路 B 站浏览与互动**：推荐、热门分区、动态、搜索（热搜榜 + 实时联想 + 综合/播放/新发布/弹幕排序）、UP 主投稿空间、个人资料库（稍后再看、历史记录、收藏夹、关注列表）、本地离线历史与多级撤回栈。
- **灵活的无痛登录体验**：支持头显内嵌网页登录（推荐，无需摘头显）、手机局域网辅助扫码确认、以及头显端原生二维码扫码三种方式，自动适配宽屏、窄窗、竖屏与矮横屏，完整支持键盘/手柄焦点导航与 ESC 关闭。
- **沉浸式影院播放内核**：
  - 支持 DASH（HEVC / AVC / AV1 + Hi-Res / Dolby 音频）与 MP4 播放，支持热切清晰度无黑屏无缝移交、CDN 主备镜像自动回退、HTTP 403/410 过期流刷新与预算熔断、解码器 `MediaCodec.flush` 静默自愈与卡顿看门狗。
  - **O(1) 轨道调度弹幕引擎**：支持滚动/顶部/底部弹幕、屏蔽词与透明度/字号/区域定制、实时发弹幕、弹幕列表名场面搜索与一键空降、高能进度曲线与雪碧图拖动帧预览。
  - **效率观影工具箱**：倍速播放（0.5x–2.0x）、长按画布临时 2.0x/3.0x 加速、A-B 区间复读、自动跳过片头/片尾、精准空降跳转面板、水平镜像播放、章节切换、CC 字幕、SponsorBlock 跳过恰饭、手机扫码进度接力、稍后再看连播队列与合集连播。
  - **伴随详情与楼中楼**　详情栏提供简介、选集、弹幕、热评、相关推荐和笔记，支持一键三连（长按点赞）、投币、多收藏夹勾选、热评回复预览与楼中楼展开、评论/简介时间码与 BV 号富文本跳转。
- **手柄与外接键盘全快捷键**：支持 `空格`/`K`（播/停）、`←`/`→`/`J`/`L`（退/进 10 秒）、`[`/`]`（降/升倍速）、`M`（静音）、`D`（弹幕开关）、`C`（展开/收起详情栏）、`Enter`/中键、手柄 `A`/`B` 与系统媒体键，并内置可方向键滚动的「MR 手势与操作指南」。
- **性能与缓存优化**：64 MiB 图片磁盘缓存（解耦网络与解码并发、退后台保盘）、线程安全有界 LRU + 单飞防重的高频接口短时内存读缓存（带账号变更原子全清与写操作失效护栏）、浏览树断点重组隔离。

## 快速构建与测试

### 环境要求
- JDK 21
- Android SDK（`compileSdk 37`，`buildToolsVersion 37.0.0`）
- 首次构建需联网拉取 Maven Central、Google Maven 及 PICO Spatial SDK 依赖，随后可使用 `--offline` 离线构建与测试。

### 常用命令

```bash
# 运行双变体全部单元测试（含 Robolectric 视觉回归与并发/自愈单测）
./gradlew :app:testSpatialDebugUnitTest :app:testCompat3dDebugUnitTest

# 运行双变体 Lint 静态检查
./gradlew :app:lintSpatialDebug :app:lintCompat3dDebug

# 构建双变体 Debug APK
./gradlew :app:assembleSpatialDebug :app:assembleCompat3dDebug
```

产物位于：
- 原生空间版：`app/build/outputs/apk/spatial/debug/app-spatial-debug.apk`
- 3D 兼容版：`app/build/outputs/apk/compat3d/debug/app-compat3d-debug.apk`

## 项目结构

```text
app/src/main/java/dev/lethewind/bilispace/
├── api/       # B 站 WBI 签名接口、Cookie 持久化、弹幕/字幕/高能曲线解析与 BiliReadCache 短时缓存
├── cinema/    # 原生空间 3D 弧形巨幕影院 Stage 场景与空间控件
├── model/     # 不可变 UI 状态模型、设置持久化与动作契约
├── player/    # Media3 播放控制器、流组装与 CDN 回退、自愈看门狗、统计采样与视频输出
├── state/     # 应用主控制器、分页加载、播放交互/控制/资源/图片缓存协作者
└── ui/        # 空间玻璃态主题、浏览主窗、播放器窗、伴随详情、弹幕渲染、快捷键与登录浮窗
```

更多设计细节参见：
- [空间 UI 设计规范](docs/SPATIAL_UI_DESIGN.md)
- [MR 手势与空间交互规范](docs/MR_GESTURES_SPEC.md)
- [离线视觉回归指南](docs/VISUAL_UI_TESTS.md)
- [真机回归剧本与 Debug 诊断](qa/README.md)
- [版本更新记录](docs/CHANGELOG.md)

## 免责声明

本项目为个人学习与研究用途的第三方哔哩哔哩客户端，与哔哩哔哩（Bilibili）或 PICO 官方无任何隶属关系。所有视频、弹幕、评论等数据均直接来自 B 站公开接口，应用不收集或上传任何用户凭据。

## License

本项目采用 [MIT License](LICENSE) 开源。

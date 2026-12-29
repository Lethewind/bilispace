# BiliSpace 哔哩空间 · 空间 UI 设计规范（v0.3）

> 适用：PICO Space Pro · PICO OS 6 · Spatial SDK BOM 6.3.4（`com.pico.spatial.ui:*`）
> 代码落地：`app/src/main/java/dev/lethewind/bilispace/ui/`（主题令牌见 `BiliSpatialTheme.kt`，v0.3 增量契约见 `SpatialV2Contract.kt`）
> v0.3 根据真机反馈调整了内嵌播放、播控显隐、注视提示和 UP 主入口。
> v0.2 依据：v0.1 真机（PICO Space Pro）实测反馈 —— 浅色发灰、注视无提示、一屏条目太少、搜索框文字不居中、热搜常驻、播放器灰色粗边框 + 播控条异常、登录必须摘头显、缺少设置页。

## 0. v1.2 影院烟熏玻璃（与下文冲突时以本节为准）

- **默认深色**。画布由 `biliCinemaCanvas` 绘制：`#0B0C10` → `#13151B`（95% 不透明）、顶部冷白微光、四周暗晕。浅色为珍珠灰，任何大面积表面都不用纯白。
- **选中态是白玻璃**（`selectFill`），主按键是实心白（`keyFill`，浅色下为墨色）。`#FB7299` 只用于进度、6dp 状态点、点亮的图标和开关轨道，不再作为大块填充。
- **镜面切边只在左上**：`biliRimHighlight` 在对角线 52% 处消失，不画四周描边。
- **顶栏最多两层**：页面筛选占用副标题的位置；只有收藏夹有第二行。可用宽度不足 960dp 时，工具移到第二行，总数仍是两行。
- **`railGlass` 只能画在窗口画布上**。伴随栏等独立窗口背后没有画布，须用 `floatingGlass`。
- 圆角：视频卡片 20dp（矮窗 16dp）。导航轨宽 88dp。
- 唱片统一由 `VinylArt.kt` 绘制：纹路属于唱片，可以旋转；反光属于环境，始终不动。

## 1. 设计立场

| 借鉴 | 取什么 | 不取什么 |
| --- | --- | --- |
| visionOS「Buno」式空间影院 | 通透单层玻璃、内容即界面、按需显示播控、调暗环境 | 大面积彩色玻璃、多层模糊叠加 |
| BV / PiliPlus 大屏客户端 | 高信息密度：封面 + 双行标题 + UP 主，**默认一屏 4 列** | 手机端密集小字、底部 Tab、长按菜单 |
| PICO OS 6 Cloud Crystal | 系统材质 + 顶部微高光描边、眼动悬停辉光、**注视停留出现名称提示**、提交音效 | 自绘假阴影堆叠、悬停震动 |

**四条铁律**：① 一个区域只有一层玻璃；② 一切可交互目标 ≥ 60dp（Chip ≥ 56dp）；③ 任何时候不突然弹出键盘、**播控显隐不改变画布尺寸**；④ 每个纯图标按钮都有中文悬停提示。

## 2. 视觉体系

### 2.1 双外观：Cloud Light / Obsidian Dark（`BiliSpatialPalettes`）

`BiliSpatialTheme(appearanceMode: UiAppearanceMode = SYSTEM)`：`LIGHT` → Cloud Light，`DARK` → Obsidian Dark，`SYSTEM` → 读取 `Configuration.uiMode` 跟随系统深浅色。v0.1 的 `BiliSpatialTheme { … }` 写法仍然可以编译。

| 令牌 | Cloud Light（通透浅色） | Obsidian Dark（深邃暗色） | 用途 |
| --- | --- | --- | --- |
| windowTint | `#C8F3F5FA` | `#C80C0E13` | 叠在系统材质上的窗口底色 |
| railGlass | `#DCF7F9FC` | `#BF171920` | 导航轨、伴随栏 |
| floatingGlass | `#EBFFFFFF` | `#EB1A1C24` | 常驻底栏、弹出层、Toast |
| cardSurface / cardHover | `#E8FFFFFF` / `#F8FFFFFF` | `#E41E2028` / `#EB292B35` | 卡片阅读面（玻璃内，不再模糊） |
| inkPrimary / inkSecondary / inkMuted | `#141821` / `#303B50` / `#404C60` | `#F4F5F7` / `#C3C7CF` / `#ACB2BF` | 主 / 次 / 辅助文字 |
| rimLight | `#CCFFFFFF` | `#4DFFFFFF` | 138° 顶部/左侧微高光描边 |
| subtleBorder（hairline） | `#24141821` | `#1FFFFFFF` | 分割线、输入框描边 |
| tooltipFill / tooltipInk | `#F2141821` / `#FFFFFF` | `#F5FFFFFF` / `#141821` | 悬停提示（与玻璃反相，保证高对比度） |
| pinkInk / blueInk | `#8C1946` / `#004C78` | `#FF9DB9` / `#6FD3FA` | 文本级强调色（浅色下加深，保证对比度） |

- **根治 v0.1「浅色是脏灰」**：浅色全部使用高 alpha 的**冷调白**（`F3F5FA / F7F9FC / FFFFFF`），不用任何中性灰。在明亮客厅的 MR 透视里，环境色无法把面板染灰；控件填充改为 `#141821` 的 6–10% 墨色，而不是白色叠加。
- **深色微调**：底色更冷、更通透一点（`A6` 透明度），卡片略亮，避免偏黑发闷。
- **与影院调暗彻底解耦**：调暗只把播放器背景切到 `theaterBackdrop #F2050608`（宿主层同时调暗主窗口），**不切换 palette**。浮动播控固定用深色，常驻底栏跟随外观。
- 跨窗口同步：主窗口把当前外观写入 `SpatialUiSession.appearanceMode`；`UiV2PlayerExtra.appearanceMode == null` 时独立影院窗口跟随这个值，设置里切换外观后，巨幕窗口也会立即换肤。

品牌色不变：**樱花粉 `#FB7299`** 是唯一的主行动色，**科技冰蓝 `#00AEEC`** 只表示信息或状态，**金色**用于投币、调暗和恰饭。

### 2.2 Cloud Crystal 单层毛玻璃

- `biliGlassSurface(fill, rim, radius, elevation, clipContent)` / `biliThemedGlass(...)`（按外观调整阴影强度）。
- v0.2 新增 `clipContent = false`：导航轨、播控底栏、伴随栏、登录弹窗、错误条不再裁剪子内容，这样悬停提示和进度预览卡可以浮出玻璃边界。
- 高光洗色改用圆角矩形绘制，不裁剪时也不会溢出圆角。

### 2.3 同心圆角

```
窗口/导航轨/伴随栏/弹出层/播控底栏 28dp = 内边距 12dp + 卡片 16dp
控件 14dp；胶囊/徽章 全圆角；影院画布 12dp（无描边、无外边距）
```

### 2.4 1.75m 阅读字号阶梯（`BiliType`）

| 级别 | 字号 / 行高 | 字重 | 场景 |
| --- | --- | --- | --- |
| pageTitle（v0.2） | 24 / 30sp | SemiBold | 紧凑顶栏页面标题（替代 30sp hero，省下纵向空间） |
| title | 22 / 29sp | SemiBold | 弹窗标题、设置分组标题、空态标题 |
| subtitle | 18 / 24sp | SemiBold | 区块标题、画布信息条标题（20sp） |
| cardTitle / cardTitleDense（v0.2） | 17/24sp · **16/21sp** | SemiBold | 3 列 / 4–5 列卡片标题（固定 2 行） |
| body | 17 / 25sp | Medium | 正文、评论、搜索输入（18/24sp） |
| meta / mono / tooltip | 14–15sp | Medium / SemiBold | UP 主、时间戳、清晰度、悬停提示 |
| caption | 13sp | SemiBold | 徽章、时长、播放量（下限，不再缩小） |

### 2.5 图标

`res/drawable/ic_bili_*.xml`：24dp 视口、2dp 圆头圆角描边、纯白绘制，由 `Icon(tint)` 着色。v0.2 新增：`back`、`settings`、`subtitle`（CC）、`skip`（跳过恰饭）、`globe`（网页登录）、`phone`（局域网辅助）、`appearance`、`grid`、`storage`、`window`、`info`。v2.6 新增：`repeat`（循环模式）、`ab_loop`（A-B 复读）、`prev_chapter` / `next_chapter`（上/下一章，底部断开的线段代表章节）。

## 3. 眼动 + 捏合人体工学

| 规则 | 数值 | 实现 |
| --- | --- | --- |
| 最小热区 | **≥ 60dp**（Chip ≥ 56dp） | `BiliTokens.HitMin`、`BiliIconButton` 固定 60dp |
| 相邻间距 | 播控同组 8dp + 60dp 圆形热区（视觉中心距 68dp），组间 16dp；网格列距 14dp / 行距 16dp | `ControlGap`、`BiliTokens.GridGapH/V` |
| 危险操作间距 | **≥ 24dp** | “退出登录”“关闭/重试”与相邻控件 24dp |
| 悬停反馈 | 系统辉光 + 卡片 1.03× 微抬升 + 描边增亮 | `spatialHoverEffect()` + `hoverable` + 无回弹弹簧 |
| **悬停提示** | 注视停留 **180ms** → 目标正上方浮出名称胶囊 | `SpatialTooltip.kt`（见 §3.1） |
| 提交反馈 | 仅在点击时：系统音效 + 手柄轻触 | `rememberBiliFeedback()`；**悬停和提示都不发声、不震动** |
| 拖拽 | 进度条 52dp 高热区，注视时轨道 6→10dp；悬停/拖拽时显示帧预览，松手才 seek | `CinemaScrubber` + `ScrubPreviewCard` |

### 3.1 眼动注视悬停提示 `SpatialTooltipBox` / `SpatialTooltipIconButton`

- **触发**：`MutableInteractionSource` + `collectIsHoveredAsState()`；连续悬停满 `SpatialTooltipDefaults.DelayMillis = 180ms` 才显示。这个时长能过滤扫视时的眼跳，不会在视线划过一排按钮时连闪。
- 浅色悬停使用亮白底、1.5dp 粉色描边和柔和阴影。提示文字加粗，浅色主题用深墨白字，深色主题用霜白底深墨字。160ms 淡入上浮，移开后 120ms 淡出。
- 提示由独立的 `Popup` 绘制，避开父级动画和裁剪。定位器优先在锚点上方居中，顶部空间不足时翻到下方，左右限制在窗口内。窗口同时设置不可聚焦和触摸穿透标志。捏合后提示收起，移开视线再返回才重新触发。
- 播放器的图标、选项、清晰度、倍速、立体模式、影院环境、UP 主名片和互动按钮均有提示。纯图标按钮复用提示作为无障碍名称。

## 4. 主浏览窗口

```
┌──────┐┌──────────────────────────────────────────────────────────┐
│ Rail ││ 标题 · 说明                         [🔍] [⟳] (账号胶囊)  │ ← 72dp 紧凑顶栏
│ 推荐 ││ [热门分区胶囊 | 60dp 搜索框 + 联想 | 我的子标签]           │
│ 热门 ││ ┌────┐┌────┐┌────┐┌────┐   默认 4 列（3/4/5 可选）        │
│ 动态 ││ └────┘└────┘└────┘└────┘   16:10 封面 · 2 行标题 · 单行 UP │
│ 搜索 ││ ┌────┐┌────┐┌────┐┌────┐                                  │
│ 我的 ││ └────┘└────┘└────┘└────┘                                  │
│ ⚙设置││   …也可能是：设置页 / UP 主空间                              │
│ (👤) ││                                                           │
└──────┘└──────────────────────────────────────────────────────────┘
```

- **导航轨**（104dp）：五个主分区，下方新增「设置」，最底部是账号入口（头像或「登录」）。每一项都有悬停提示。
- **紧凑顶栏**（72dp，原来 84dp 加 30sp hero）：标题和说明放在同一行；右上角**常驻「搜索」按钮**，任何页面一步直达搜索；旁边是刷新按钮（加载中旋转并禁用）和账号胶囊。

### 4.1 高密度网格

- 列数读取 `UiAppSettings.gridColumns`（**默认 4**，范围 3–5）；列距 14dp、行距 16dp；外边距收到 4dp，整个窗口外边距 16dp。
- 卡片结构：16:10 封面（右上徽章、左下播放与弹幕数、右下时长，历史/稍后再看显示进度）+ 内边距 12dp + 2 行标题（4–5 列时 16/21sp）+ 单行「头像 · UP 主 · 时间」（13sp）。
- 以 1360×765 窗口、4 列为例：卡片约 264dp 宽，封面约 165dp 高，整卡约 255dp 高，一屏 **8–12 张**清晰可读；整张卡片都是热区，远大于 60dp。
- 推荐、热门、动态、搜索结果、我的（历史 / 稍后再看 / 收藏夹）和 UP 主空间统一使用这套网格；距底部不到 2 行时自动加载更多。
- **热门**页顶部有一行轻量分区胶囊（全部 / 科技 / 知识 / 游戏 / 动画 / 音乐 / 影视 / 美食，对应 `UiPopularCategory.rid`），每个分区单独记住滚动位置。
- 骨架屏为 3 行 × 当前列数。

### 4.2 搜索

- **垂直居中修复**：v0.1 的 PICO `TextField` 自带容器最小高度，并为浮动标签预留了不对称的顶部内边距；占位文字又用了不同的行高（body 25sp），所以文字和光标偏上或偏下。v0.2 改成自绘 60dp 胶囊，结构为 `Row(CenterVertically)` → `BasicTextField`；输入文字和占位文字共用同一个 `TextStyle`（18/24sp，`LineHeightStyle(Center, Trim.Both)`），两者放在 `Box(contentAlignment = CenterStart)` 里，光标为粉色 `SolidColor`。输入框仍然**不自动获取焦点**。
- **实时联想**：`searchQuery.isNotBlank() && suggestions.isNotEmpty() && 未收起` 时，在搜索框正下方展开毛玻璃联想卡片（悬浮在结果上方、不挤压布局，宽度与输入框一致）。匹配词用粉色加粗高亮，会先剥离 B 站 `<em class="suggest_high_light">` 标签；捏合一下直接提交。继续输入会重新展开，提交后自动收起。面板可见时移除空态提示。浅色填充为 `#FAFFFFFF`，深色为 `#F5191D28`。
- **排序胶囊**：搜索后显示「综合排序 / 最多播放 / 最新发布」（`UiSearchOrder`，`apiValue` 对应接口的 `order` 参数）。
- **热搜只在空闲态出现**：只有在 `searchQuery.isBlank() && searchResults.isEmpty() && !searchSubmitted` 时才显示两列大号热搜榜（`shouldShowHotSearch`）。用户一旦输入文字或发起搜索，热搜立刻完全隐藏，v0.1 结果页上方的热搜胶囊也已删除。

### 4.3 UP 主投稿空间

在视频卡片作者行、播放顶栏或详情名片点击头像和名字，调用 `onOpenUploaderSpace(mid, name)`。卡片缺少有效 mid 时保留原本的视频点击行为。

投稿页在头像与投稿统计旁提供「搜索 TA 的投稿…」输入框。点击右侧搜索图标聚焦或提交，键盘搜索键走同一回调 `onSearchUploaderSpace(query)`。清空会提交空串。宿主通过 `UiUploaderSpace.searchQuery` 和对应的投稿列表回传结果。在宿主尚未接入时，仅在当前 UP 主已加载的投稿中匹配标题，不改变全站搜索。

### 4.4 状态

首次加载显示呼吸光骨架；空态为居中玻璃卡 + 刷新；动态/我的未登录时引导「登录哔哩哔哩」（文案推荐免摘头显的网页登录）；错误以顶部可关闭的红色玻璃条呈现。

## 5. 播放器：无边框画布与双模式播控

### 5.1 真机根因（PICO Space Pro `dumpsys window windows`）

1. **外围灰边**：v0.1 播放窗口 2720×1530px，视频只落在 `(57,32)–(2663,1498)`。四周 `padding(16dp)` 加 28dp 圆角卡片，透出系统材质和 windowTint，形成一圈灰框。
2. **`windows.Toolbar` 畸形灰条**：`Toolbar` 会创建 `SpaceWindowAttributes{type=2, materialBgType=1, cornerRadius=64.0, isExtWin=true}` 的独立系统玻璃壳，强制套上 64px 大圆角灰玻璃，裁切多行播控；内容隐藏后还会残留一根 48×128px 的空灰柱挂在画面下方。

### 5.2 内嵌与独立窗口

浏览树和内嵌播放器共享主窗口的顶层 `Box`。播放期间继续测量浏览树，跳过放置。导航轨、16dp 外边距和网格都留在浏览树内，播放器独占整个主窗口。左上角「返回列表」有 60dp 高的热区。点击只关闭播放器，保留网格实例与偏移。

| 模式 | 画布与播控 | 显隐 |
| --- | --- | --- |
| 默认自动隐藏 | 视频表面占满窗口，视频按原始比例适配。深色胶囊浮于底边上方 14dp，字幕随之上移。 | 播放中空闲 3.5 秒后，信息条和底栏淡出。轻点、暂停或悬停底部 64dp 即可唤醒。面板打开、拖动或悬停控件期间停止计时。 |
| 播控栏常驻显示 | 按 16:9 计算画布，正下方留 12dp 间距，再放独立底栏和 8dp 底部余量。 | 始终显示，底栏与画面无重叠。 |

底栏可用宽度小于 1320dp 时，按钮拆成两行，高度从 128dp 增至 196dp。顶栏与底栏均可进入全屏影院环境。立体模式胶囊显示当前选项，提供 2D、左右 3D、上下 3D 三种模式。影院调暗只改变背景。

内嵌模式默认收起详情。点击「详情 / 评论」后，右栏在 280ms 内滑入，同步让出视频宽度。1360dp 窗口中视频占 980dp，侧栏占 380dp。顶部固定 UP 主、关注、三连、点赞、投币、收藏、稍后再看，下方可切换简介、选集、热评与相关推荐。计数来自视频信息，未提供稍后再看计数时显示操作状态。独立巨幕沿用右侧 `Subwindow`。

### 5.3 进度条帧预览（videoshot 雪碧图）

- 数据：`UiV2PlayerExtra.videoshot: UiVideoshotInfo?`，字段 `imageUrls / imgXLen / imgYLen / imgXSize / imgYSize / indexSec`，来自 `x/player/videoshot`（HD 拼图，单帧 480×270，免登录）。
- 定位：`locateFrame(timeMs)` 在 `indexSec` 上二分查找最后一个 ≤ 当前秒的帧（`indexSec` 为空时按 `durationSec` 均分），得到 `sheetUrl, srcX, srcY, srcWidth, srcHeight`（以声明的拼图尺寸为坐标系）。
- 加载：`BiliImageCache.loadSheet(url)` 通过 `fetchAndDecode` 携带 `Referer: https://www.bilibili.com/` 与桌面浏览器 User-Agent，**不加 CDN 缩放后缀**、按原图解码（RGB_565 省一半内存）。只有边长超过 GPU 安全上限 4096px 时才做 2 的幂降采样，此时用 `UiVideoshotFrame.scaledTo(bitmap.width, bitmap.height)` 按实际 Bitmap 尺寸等比换算坐标，避免裁错帧。拼图使用独立的 32MB LRU，有新的 videoshot 时预热前 3 张。
- 呈现：注视或拖拽进度条时，在拇指正上方淡入一张 **240×135dp 的 16:9 圆角毛玻璃预览卡**，用 `Canvas.drawImage(sheet, srcOffset, srcSize, dstOffset, dstSize)` 直接裁出那一帧（不额外解码、零延迟），下面是高对比度时间戳胶囊。卡片水平跟随拇指，可以略微超出进度条两端（两侧各有 84dp 时间标签）。字幕会额外上移，避开预览帧。没有 videoshot 时只显示时间戳胶囊。

## 6. 免摘头显三合一登录（`QrLoginModal`）

| 选项卡 | 方式 | 关键实现 |
| --- | --- | --- |
| **网页登录（推荐）** | 在头显内直接用短信验证码或密码登录 | `AndroidView` 嵌入 `WebView` 加载 `https://passport.bilibili.com/login`；`onPageFinished` / `doUpdateVisitedHistory` + 1.5s 轻量轮询读取 `CookieManager`。`SESSDATA` 和 `bili_jct` 都拿到后，合并成 `Cookie` 头回调 `onWebCookiesCaptured(cookieStr)`。打开前先清空 WebView 的 Cookie，避免退出登录后又被旧会话自动登录回去 |
| **手机局域网辅助** | 手机连同一 Wi-Fi，浏览器打开头显地址后扫码确认 | 40sp 等宽超大字号显示 `lanCompanionUrl`（如 `http://192.168.x.x:xxxx`）+ 一句话指引 + 三步胶囊 +「刷新地址」；地址为空时调用 `onRefreshLanCompanion` |
| **头显二维码** | 保留 v0.1 | ZXing 白底黑码、1 模块静区、`FilterQuality.None`，状态遮罩与刷新逻辑不变 |

浅色和深色遮罩分别为 `#88141821` 和 `#B8090B11`。卡片以 `#F8FFFFFF` 和 `#F5171B26` 预合成到中性底色，消除封面透字。弹窗宽 780dp，分段选项卡高 56dp，内容区 470dp；外观跟随宿主主题（不再在弹窗内嵌套重置主题）。

## 7. 设置页（`SettingsView`）

入口在导航轨底部「设置」，显示在主窗口内容区，由四张分组玻璃卡组成：

1. **外观与显示**：外观模式三张实时预览卡（跟随系统 / 浅色通透 / 深色影院，每张都用对应 palette 在假透视背景上渲染迷你窗口）；列表密度（3 列舒适 / 4 列默认 / 5 列极速）。
2. **播放与窗口**：**独立巨幕窗口播放**和**播控栏常驻显示**（默认均关闭）；默认画质 4K / 1080P60 / 1080P / 720P；优先 HEVC；自动连播分 P；默认倍速；SponsorBlock 自动跳过恰饭。
3. **弹幕与字幕**：默认开启弹幕；不透明度 / 字号 / 显示区域 / 速度快捷胶囊；默认开启 AI / CC 字幕。
4. **账号与存储**：头像、昵称、等级、UID +「切换账号」+（间隔 24dp）「退出登录」，未登录时显示「登录」；图片缓存显示当前占用 +「清理缓存」（未接入后端时回退为清空内存 LRU）；关于哔哩空间 v0.2.0。

开关行整行可点（60dp），每次修改都通过 `onSettingsChange` 回传完整的 `UiAppSettings`；主窗口先在本地镜像生效，外观和列数可以立即预览。

窗口尺寸等级由 `BiliWindowClass.kt` 统一计算：宽度 Compact < 760 dp、Medium 760–1359 dp、Expanded ≥ 1360 dp，高度 Short < 540 dp、Standard ≥ 540 dp。Expanded 下设置页分两栏并各自滚动，左栏为外观与账号，右栏为播放与弹幕；其余宽度保持单栏。只取决于自身可用宽度的部件使用 `BiliBreakpoints`。

## 8. v0.3 合流契约（`SpatialV2Contract.kt`）

- `MainBrowseWindow(state, actions, modifier, v2 = UiV2BrowseExtra(), v2Callbacks = UiV2Callbacks(), embeddedVideoSurface = null)`
- `PlayerCinemaWindow(state, actions, videoSurface, modifier, v2 = UiV2PlayerExtra(), v2Callbacks = UiV2Callbacks())`
- `QrLoginModal(state, onRefresh, onDismiss, loginMethod, onLoginMethodChange, webLoginUrl, onWebCookiesCaptured, lanCompanionUrl, lanCompanionLoading, onRefreshLanCompanion)`
- 所有新参数都有默认值，v0.1 调用签名 100% 兼容。合流时把后端 State 映射成 `UiAppSettings / UiV2BrowseExtra / UiV2PlayerExtra`，把处理函数绑定到 `UiV2Callbacks`。可空回调（`onSuggestionPick / onClearImageCache / onSwitchAccount`）未绑定时 UI 有合理的回退行为。
- 主窗通过 `SpatialUiSession` 同步当前会话的常驻偏好。宿主需持久化 `UiAppSettings.alwaysShowPlayerControls` 并映射到 `UiV2PlayerExtra.alwaysShowControls`。
- 宿主绑定 `onEnterCinemaStage`、`onVideo3dModeChange`，并回传 `theaterStageActive` 与 `video3dMode`。离线测试覆盖界面和回调，实际弧幕、双目显示及远端投稿搜索由宿主实现。

## 9. 弹幕渲染规范（沿用 v0.1）

- 纯 Compose `Canvas`，每帧只触发绘制、不触发重组；文字用原生 `Paint` 绘制：先画柔和的深色描边，再画填充。
- 时钟以 `positionMs` 为锚点按帧插值；跳变超过 1.2s 时清屏，并用二分查找重新定位。
- 滚动弹幕按轨道调度；顶部/底部弹幕停留 4s；没有空闲轨道时丢弃。

## 10. 性能与稳健性

- 图片：OkHttp 请求带 `Referer`/`User-Agent`；封面利用 CDN `@{w}w_{h}h_1c.webp` 按需缩放；48MB 封面 LRU + 32MB 拼图 LRU；同一地址的并发请求只下载一次。
- 动效：统一使用无回弹弹簧和 ≤ 420ms 的渐变；悬停提示 160ms 淡入 / 120ms 淡出。
- 所有界面只依赖 `MainBrowseUiState` / `PlayerUiState` / `BiliSpaceActions` 以及 v0.3 契约；内部只保留纯 UI 状态（显隐、弹出层、拖拽预览、本地设置镜像）。

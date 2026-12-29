# BiliSpace 离线界面回归

在仓库根目录运行。开发机使用 JDK 21、Android SDK 37 和已缓存的 Gradle 依赖。无需启动模拟器、桌面或头显。

```sh
export JAVA_HOME=/path/to/jdk-21
export ANDROID_HOME=/path/to/android-sdk
export PATH="$JAVA_HOME/bin:$PATH"

# 仅重新生成截图并检查交互
./gradlew --offline --max-workers=6 :app:testSpatialDebugUnitTest --rerun --tests '*VisualUiTest' \
    :app:testCompat3dDebugUnitTest --rerun --tests '*VisualUiTest'

# 发版前执行全量测试并构建调试包
./gradlew --offline --max-workers=6 :app:testSpatialDebugUnitTest :app:testCompat3dDebugUnitTest \
    :app:assembleSpatialDebug :app:assembleCompat3dDebug :app:lintSpatialDebug :app:lintCompat3dDebug
```

新机器先联网运行一次全量命令，用于缓存构建依赖和 Robolectric 的 Android 15 运行库。在离线模式下，Gradle 会让 Robolectric 从 `~/.m2/repository/org/robolectric/android-all-instrumented/15-robolectric-13954326-i7/` 直接读取运行库。升级 Robolectric 或测试 API 时同步检查这个目录。加上 `--rerun` 可强制执行测试，避免复用上次截图。

## 审阅截图

空间版截图在 `app/build/visual-checks/`，兼容版截图在 `app/build/visual-checks-testCompat3dDebugUnitTest/`，随构建输出清理。测试报告在 `app/build/reports/tests/` 下对应变体的子目录。打开 `VisualUiTest` 的标准输出可查看实际布局坐标，单位为像素。

| PNG | 验证内容 |
| --- | --- |
| `01_main_light_4col.png` | 浅色首页，前两行均有四个互不重叠的封面 |
| `02_main_dark_4col.png` | 经设置切换深色，在热门页点击科技分区，复查四列 |
| `03_search_suggestions.png` | 先确认热搜可见，点击输入框，输入「山海」后检查联想 |
| `04_search_results.png` | 点击搜索，检查结果、输入框垂直居中、热搜标题和全部热词消失 |
| `05_settings.png` | 已登录，四组设置分两栏显示：左栏外观、账号，右栏播放、弹幕，两栏互不越界。窗口加高到 1360×2050 dp，便于一次审阅完整列表 |
| `06_login_modal.png` | 依次打开网页登录、手机辅助和头显二维码，等待本地测试二维码生成 |
| `07_player_cinema.png` | 视频填满 16:9 画布，字幕在画面内，播控栏在下方并保留 12 dp 间距。截图后点击暂停、跳转、拖动进度条并检查预览时间 |
| `08` 至 `18` | 播控显隐、内嵌详情、弹层、返回列表、悬停提示与进度条预览 |
| `19_canvas_seek.png` | 横拖四分之一画宽，显示 240×135 dp 雪碧图与 03:30、+30 秒。取消或拖回原点后不跳转 |
| `20_canvas_brightness.png` | 左侧下拖至 70%，仅在视频上覆盖黑色遮罩 |
| `21_canvas_volume.png` | 右侧上拖，读取媒体音量，核对取消还原、松手保留和提示淡出 |
| `22_canvas_double_tap.png` | 依次双击左、中、右，核对三次命令及右侧快进徽章 |
| `23_like_hold.png` | 长按途中粉金进度环。另测短按、未满松开、移出、长按达标仅提交一次 |
| `24_stage_scale.png` | 注入缩放倍率，渲染生产舞台面板，验证 132% 保存提示消失后仍能点选「巨幕」 |
| `glass_*` | 影院玻璃的首页、热门、搜索、我的、黑胶架、播控、画面墙、听播和设置。检查顶栏高度、近白像素低于 6%、首页小电视、等级与会员标签的中性色。黑胶架在 1320×800 和 1360×910 dp 下检查第二排中间作者行完整、播控净距至少 8dp、第三排封面可见至少 16dp，另覆盖 1240×700、720×480 dp 小窗 |
| `v26_settings_*` | 1920×1080、1360×765、1360×2050 dp 双栏和 960×540 dp 单栏设置页，深浅主题各一套。`_end` 为两栏滚到底部 |
| `v26_uploader_space_*` | UP 主空间打开时导航轨没有任何分区高亮，对照 `v26_popular_*` |

测试窗口包括 1360×765 dp、1360×910 dp 和设置长图。全部使用 xhdpi 和中文环境。测试检查中文字体、分辨率和采样颜色数量，仍需人工检查换行、对比度和遮挡。

## 测试边界

- `VisualUiTest` 在普通 `Application` 和 `ComponentActivity` 中挂载生产 `MainBrowseWindow` 与 `PlayerCinemaWindow`，使用 PICO 的 Compose 语义树定位控件。点击和拖动通过 Android 触摸事件送入视图，文字输入走 `SetText`。每个测试独立推进 Compose 帧和主线程，使用 Robolectric Native Graphics 将视图绘入位图。
- 生产主题初始化工具栏时需要 PICO 的深度接口。`src/test/java/android/view/ISpaceWindowAttributes.java` 仅给测试提供层级值。测试目录同包的 `SpaceFlingCheckerProxy` 记录侧栏惯性滚动结束回调，两个替身都不会进入应用包。测量容器时取子节点的最近公共布局祖先，沿修饰符向外找到包含内边距的边界。
- `VisualFixtures` 提供合成数据、回调、本地封面、雪碧图与视频帧。图片缓存字段改名时需更新测试中的缓存预填逻辑。WebView 使用 `about:blank`，二维码指向保留的无效示例域名。测试不登录真实账号，不调用业务服务。
- 实际视频解码、网页认证、透视合成、空间子窗口和手柄反馈仍需设备验证。已覆盖内嵌详情与分 P。舞台面板测试不创建 3D 实体。真实双手命中、注视高光和设备音量策略仍需头显验证。

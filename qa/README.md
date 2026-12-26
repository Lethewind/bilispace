# BiliSpace 真机回归剧本与 Debug 诊断

- `bilispace_regression_flow.json`：交给 `pico-qa replay` 执行的语义回归剧本（剧本 JSON v1）。
- Debug 包内置的诊断黑匣子：不接 ADB 也能查到最近事件、播放自愈计数和上一次崩溃。

## 运行剧本

`pico-qa` 在 PicoCU 仓库的 `bin/` 下，需要支持剧本 JSON v1 的版本。将 `PICO_QA_URL` 设为头显的完整服务地址（默认端口 `18768`），将 `PICO_QA_TOKEN_FILE` 设为本地授权文件的路径。

```bash
pico-qa replay --url "$PICO_QA_URL" --token-file "$PICO_QA_TOKEN_FILE" \
  --fail-fast --out /tmp/bilispace_report.html qa/bilispace_regression_flow.json
```

请保留 `--fail-fast`：默认失败后仍会继续，后面的点击和返回键就可能落在错误的页面上。
Token 不要写进剧本。

3D 兼容版的包名不同，先换包名再执行：

```bash
sed 's/"dev\.lethewind\.bilispace"/"dev.lethewind.bilispace.compat3d"/g' \
  qa/bilispace_regression_flow.json > /tmp/bilispace_compat3d_flow.json
```

### 运行前的状态

| 要求 | 原因 |
|---|---|
| 设备能访问 B 站 | 首屏和热门必须等到真实视频卡片才算通过 |
| 横向窗口，接近默认的 1320×800 dp | 少数手势使用窗口比例坐标 |
| 设置保持默认：1.0x 倍速、弹幕开启、不静音、内嵌播放 | 剧本按这些初始标签查找控件 |

`launch` 会清空任务栈，但不会杀掉进程。要测真正的冷启动，请先在系统里强行停止应用。

### 覆盖范围

| 截图 | 检查内容 |
|---|---|
| 01–02 | 推荐、热门：标题正确，视频卡片已渲染 |
| 03–06 | 搜索、我的、设置（顶部与底部） |
| 07 | 操作指南弹窗：点弹窗内部不关闭；点导航栏上方的遮罩只关闭弹窗，不会切页；返回键只关弹窗 |
| 08 | 登录弹窗：打开后用返回键关闭。已登录时没有此入口，自动跳过 |
| 09–11 | 播放控件、清晰度面板、倍速切换并恢复 1.0x；另验证弹幕开关并恢复 |
| 12–13 | 详情栏的选集、弹幕、热评、相关推荐、简介；返回键先收起详情栏 |
| 14 | 关闭播放器后回到推荐页 |

每张截图都带布局审计（热区小于 44 dp、越界、重叠等）。

### 安全边界

- 不点赞、投币、三连、收藏、关注，不发弹幕或评论，不退出登录，也不输入任何文字。
- `RegressionFlowContractTest` 用白名单锁定可点击的控件，新增点击目标必须先改白名单。
- 打开视频属于真实播放：未登录时写入本机历史；已登录且播放满 15 秒时会上报云端观看进度。剧本会尽快暂停。
- 「我的」页和播放页截图可能含个人观看记录，不要公开上传。
- 中途失败时，倍速会随播放器关闭而复原；弹幕开关是持久设置，可能停在关闭状态。

### 离线验证

`RegressionFlowReplayTest` 在 Robolectric 中启动真实的 3D 兼容版应用，用模拟网络按未登录状态逐步执行这份剧本。
它不能替代真机：截图、布局审计、系统手势和空间版窗口都没有覆盖。

```bash
./gradlew --offline :app:testCompat3dDebugUnitTest --tests '*RegressionFlow*'
```

## Debug 诊断黑匣子

仅存在于 debug 构建。release 包里没有 Provider、采集代码或 `<queries>` 声明，只留一个默认为空的 `DiagnosticsSink` 接口。

地址为 `content://<包名>.diagnostics`：

| 名称 | 内容 | `query` | `call` |
|---|---|---|---|
| `summary` | 页面、窗口尺寸、播放器状态、自愈计数、最近 10 条错误 | ✓ | ✓ |
| `events` | 最近 200 条事件 | ✓（每行一条） | ✓（JSON 数组） |
| `last_crash` | 最近一次未捕获崩溃，重启后仍在；没有则为空 | ✓ | ✓ |
| `reset` | 清空内存记录和崩溃文件 | | ✓ |

结果都在名为 `json` 的列或 Bundle 键中。

在 PicoCU 等获准的应用内读取，不需要 ADB：

```kotlin
val uri = Uri.parse("content://dev.lethewind.bilispace.diagnostics")
val json = contentResolver.call(uri, "summary", null, null)?.getString("json")
```

> PicoCU 目前还没有转发这个 Provider 的 HTTP 接口。要从电脑端免 ADB 读取，需要先在 PicoCU 侧补上。

接着 ADB 时也可以直接查：

```bash
adb shell content query --uri content://dev.lethewind.bilispace.diagnostics/summary
adb shell content call --uri content://dev.lethewind.bilispace.diagnostics --method reset
```

### 访问与脱敏

- 按系统提供的调用方 UID 判断，只允许应用自身、shell、`dev.lethewind.picocu` 和同签名应用，其余抛出 `SecurityException`。
  支持为 `dev.lethewind.picocu` 配置可选的签名证书 SHA-256 指纹白名单；默认空集合时按包名兼容本地调试，所以 debug 包不要分发给他人。
- 所有自由文本在写入内存和磁盘前都会清洗：B 站 Cookie 与 Token、`Cookie`/`Authorization` 头、URL 查询参数、IPv4/IPv6 地址。
- 页面信息只含枚举、开关和数字，不记录标题、搜索词、评论或账号。
- 只捕获 Java/Kotlin 未捕获异常。native 崩溃、ANR 和被系统杀进程不会留下记录。

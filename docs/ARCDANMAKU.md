# 曲面弹幕原生库

`app/src/spatial/jniLibs/arm64-v8a/libarcdanmaku_jni.so` 只打进 spatial 变体，是预编译产物：

- 来源：`daily-token-ideas/mvp-20261228-bilispace-arcdanmaku/`（源码在仓库外：`native/`、`contracts/arcdanmaku_abi.h`、`integration/jni/arcdanmaku_jni.cpp`）。
- 构建：该目录的 `bench/build.sh`，NDK 29.0.14206865，`-std=c++20 -O3`，静态链接 libc++。
- SHA-256：`5ff164cc2cb74955abbba4a3266f776f364ef082678dcec8ba4fbe7bd103c2fd`

Kotlin 只用它做视差估计和弧形顶点。原生图集里的中文是占位笔画，应用不使用：文字由 `ArcDanmakuAtlas` 用 Android Canvas 绘制。

主机单测用同源的 x86_64 构建：`./gradlew testSpatialDebugUnitTest -PpicoJniDir=<mvp>/integration/jni/linux-x86_64`；不带该参数时原生相关用例跳过。

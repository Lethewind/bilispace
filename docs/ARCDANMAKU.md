# 曲面弹幕原生库

`app/src/main/cpp/CMakeLists.txt` 用 C++20 编译内核与 JNI。Android 通过 externalNativeBuild 选取 NDK 29.0.14206865、CMake 3.18.4 和静态 libc++，目标 ABI 为 arm64-v8a 与 x86_64。系统安装 CMake 时，在 local.properties 里设置 cmake.dir 指向包含 bin/cmake 的目录。两种 APK 都包含 pico，只有 spatial 构建 arcdanmaku_jni 并绑定 PICO 空间场景。

工作区的 BiliSpace-ArcDanmaku 提供 ABI、视差、时钟与两条网格路径。JNI 按固定容量读取数组，另提供原地清除单条景深历史的入口。Android Canvas 绘制中文图集，Route B 复用其槽位、静态索引和动态顶点。Route A 通过透明视频材质绘制同心曲面，透明通道异常时改用翻转 V 的 Unlit 纹理。

设置页的「空间弹幕」通过 `curved` 与 `zonedDepth` 保存选择，旧偏好缺省启用分区景深。单目、安全窗口、加密媒体和失效读帧使用 8 cm 净距。播放器的曲面快捷键记住上次使用的景深模式。

Linux x86_64 主机需要支持 AVX2/FMA。将 JAVA_HOME 指向 JDK 21，ANDROID_HOME 指向本地 SDK。单元测试通过 `buildHostJni` 在 `app/build/host-jni` 下构建并加载两套宿主库。也可用 `-PpicoJniDir` 指定包含两套宿主库的目录。

```sh
./gradlew --offline :app:testSpatialDebugUnitTest :app:testCompat3dDebugUnitTest
```

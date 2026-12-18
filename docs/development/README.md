# 开发与验证

[项目首页](../../README.md) · [Siril 引擎](../../native/siril/README.md) · [版本验证记录](../../validation/)

以下命令均从仓库根目录执行。

## 编译

安装 JDK 17、Android SDK 35 和 Build Tools 35.0.0。配置 ANDROID_HOME 后运行以下命令。首次编译需要联网获取 Gradle 和 AndroidX。工程已包含 ARM64 原生库和离线目标星表，盲解索引另行下载。

```sh
./gradlew assembleDebug
```

输出为 app/build/outputs/apk/debug/app-debug.apk。调试包使用构建机本地调试密钥。自行重编译后签名可能不同，卸载前先导出原片。

修改原生库后使用 NDK r27c 和 CMake 3.18+ 重建。

```sh
export ANDROID_NDK_HOME=/path/to/android-ndk-r27c
./native/build.sh
./gradlew assembleDebug
```

catalog.py 接受 KStars 的 kstars/data 目录。guide_catalog.py 使用 AT-HYG 3.2 两卷 CSV。重建与核验见[星表和第三方组件说明](redistribution.md)。索引已随工程提供，无须重新生成。参见 [第三方声明](../../NOTICE.md)。

## 测试

常规检查在仓库根目录运行 `./tools/verify.sh`，需要 JDK 17、Android SDK 35、CMake、C/C++ 编译器、zlib 开发文件和 Python 3。它会构建主机 JNI 库、生成压缩与未压缩的 FITS 测试对、构建调试 APK 并执行单元测试。默认使用两个并发任务，可用 `JOBS=4` 调整。首次构建需要联网，依赖已缓存时可加 `--offline`。

脚本在子进程内取消 `STRATUM_LIVE`、`STRATUM_EKOS` 和 `STRATUM_INDEX`，使本地基线与 CI 一致。需要外部星表、相机样片、KStars 调度样例或模拟驱动的用例会跳过。日志末尾给出执行和跳过数量。测试结果位于 `app/build/reports/tests/testDebugUnitTest/index.html`。

### 扩展验证

按需设置 `STRATUM_INDEX` 指向含盲解索引、`sky9/` 和 `wide/` 的测试数据目录，设置 `STRATUM_EKOS` 指向 KStars 的 `Tests/ekos/scheduler`。先执行上述常规检查以生成 FITS 测试对。下列最后一条命令会启动本地 INDI 模拟驱动，仅在隔离环境运行。

```sh
cmake -S native -B native/host -DCMAKE_POLICY_VERSION_MINIMUM=3.5 -DCMAKE_BUILD_TYPE=Release
cmake --build native/host --target stratum -j 4
./gradlew testDebugUnitTest
./sim-test.sh
```

第一组测试使用 fixtures/M31.fits、合成星场、协议片段和本地 JNI 库。sim-test.sh 额外在端口 17624 启动五个模拟驱动。缺省目录为 macOS KStars，其他环境可设置 INDI_BIN 和 GSCDAT。运行时确保没有其他程序占用该端口。

集成测试仅在全新、隔离的 Android ARM64 模拟器使用。Probe 会更改模拟器内应用设置和任务记录，会向主机上的模拟驱动发送动作命令。仅连接这五个模拟驱动，禁止连接真实硬件。准备好 GSC 后在第一个终端启动模拟服务。

```sh
export PATH="/Applications/kstars.app/Contents/MacOS:$PATH"
export GSCDAT="$HOME/Library/Application Support/kstars/GSC"
export GSCBIN="$GSCDAT/bin"
SIM_HOME="$(mktemp -d)"
HOME="$SIM_HOME" indiserver -m 512 -p 17624 indi_simulator_ccd indi_simulator_guide indi_simulator_telescope indi_simulator_focus indi_simulator_wheel
```

第二个终端指定空白模拟器的序列号，执行测试。模拟器通过 10.0.2.2 回连宿主机。查看输出中各阶段结果，inconclusive 表示该项未通过。

```sh
export ANDROID_SERIAL=emulator-5574
./gradlew assembleDebug assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w sky.stratum.test/sky.stratum.Probe
```

## 实现入口

- Indi 负责独立 TCP 会话、属性合并、删除通知和 Base64 流式落盘。
- Rig 编排设备命令、图像、导星和拍摄队列。Store 提供 Room、设备配置和前台服务。
- Astro 和 native/sky.cpp 负责图像读取、星点、投影和解析。Polar.kt 负责地平坐标拟合与 WCS 投影，PolarAssistant.kt 控制三拍和实时复测。
- MainActivity 与 Panels 负责平板、手机、夜视和双语交互。
- 操作方法与测试边界见 [观测指南](../manuals/GUIDE.md)。原始测试数据及验证记录见 fixtures。

## 全天盲解开发测试

native/blind.c 连接 Astrometry.net 0.97 的 C 求解核心，索引通过本地文件按分片加载。重新生成下载清单可在工程根目录运行 python3 index_manifest.py。构建 APK 不需要联网刷新清单。安装包不含盲解索引。BlindTest 使用环境变量 STRATUM_INDEX 指定下载目录，放入官方 index-4108.fits、index-4109.fits 和 index-4110.fits，再运行上一节的本地 JNI 构建和 sim-test.sh。

在专用模拟器安装主包和测试包后，可以独立测试盲解。以下命令不需要 INDI，先联网运行第一条，随后在模拟器关闭 Wi-Fi 和移动数据再运行第二条。测试会在模拟器内写入一张测试 FITS 和本地配置。

```sh
adb shell am instrument -w -e blind download sky.stratum.test/sky.stratum.Probe
adb shell am instrument -w -e blind offline sky.stratum.test/sky.stratum.Probe
```

### 大画幅压力测试

先在独立测试模拟器导入并校验 4109 索引。沿用上面的集成测试环境，使用命令

```sh
adb shell am instrument -w -e blind large sky.stratum.test/sky.stratum.Probe
```

用单独的 SIM_HOME 避免继承或覆盖日常使用的模拟相机画幅。测试用 INDI Server 的 -m 512 为本次测试留出单客户端队列空间，不能保证其他主机可用内存充足。测试完成后退出测试服务器。large 测试需要模拟驱动支持 8000×7500 和 3.76 μm。运行参数、记录格式见 [早期测试记录](TESTS.md)。

### 0.6 传输测试

复用上述五驱动测试环境。large 先拍 8000×7500 再拍 6248×4176，自动开启驱动压缩并验证 .fits.fz。raw60 只测 8000×7500，不启用压缩。两种模式均使用原生接收器，测试时关闭模拟器中其他会使用相机的软件。

```sh
adb shell am instrument -w -e blind raw60 sky.stratum.test/sky.stratum.Probe
adb shell am instrument -w -e blind large sky.stratum.test/sky.stratum.Probe
```

在 macOS 构建 native/host 后可创建测试用无压缩及分块压缩参考文件。合成文件覆盖无符号 16 位像素、高亮星点和非整倍数画幅。以下命令要求两份输出文件尚不存在。

```sh
clang native/test-fz.c -I native/host/cfitsio-cfitsio-4.5.0 -I native/host/libfits native/host/libfits/libcfitsio.a -lz -o native/host/ricecheck
native/host/ricecheck native/host/control.fits native/host/compressed.fits.fz
./gradlew testDebugUnitTest
```

### 0.7 · X-T3 回放

使用专用测试模拟器，测试会改变连接设置和主相机。将 [raw.pixls.us 压缩样片](https://raw.pixls.us/getfile.php/2783/nice/Fujifilm%20-%20X-T3%20-%2014bit%2014bit%20compressed%20%283%3A2%29.RAF) 和 [未压缩样片](https://raw.pixls.us/getfile.php/2784/nice/Fujifilm%20-%20X-T3%20-%2014bit%2014bit%20uncompressed%20%283%3A2%29.RAF) 存为 2783.RAF、2784.RAF。测试 APK 在 Android 回环接口模拟 INDI 对端，正式应用没有监听端口。

```sh
./gradlew assembleDebug assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell mkdir -p /sdcard/Android/data/sky.stratum/files
adb push 2783.RAF 2784.RAF /sdcard/Android/data/sky.stratum/files/
adb shell am instrument -w -e blind raf sky.stratum.test/sky.stratum.Probe
```

两份样片都应输出 SHA256 + X-Trans color OK。测试还检查 INDI 属性切换与恢复、3 秒快览预算和 1561×1042 预览尺寸。详见 app/src/androidTest/java/sky/stratum/RafReplay.kt。

### 0.8 · X-T3 并发压力测试

使用专门的 ARM64 模拟器。按上节安装两个 APK 并上传两份 RAF，另外准备官方 index-4110.fits。模拟器上的设置会被测试改写。下面的命令只针对测试设备。

```sh
adb shell run-as sky.stratum mkdir -p no_backup/astrometry
adb shell -T run-as sky.stratum tee no_backup/astrometry/index-4110.fits < index-4110.fits >/dev/null
adb shell am instrument -w -e blind rafLoad sky.stratum.test/sky.stratum.Probe
```

- 回放使用测试 APK 内部的 TCP 端口，不会连接观测设备。ConcurrentRaf.kt 用 640×480、16 位合成 FITS，30 个星点，每次曝光 0.5 秒。校准后引入每帧 0.75 像素的水平漂移，驱动按收到的脉冲时长延迟并移动星场。主辅相机的图像数据共享 40 Mbps 速率上限，按 32 KiB 轮流发送。导星间隔按两次曝光指令抵达模拟驱动的时间差计算。
- 使用 assets/field.fits 反复盲解 M31。每次检查赤经、赤纬，不使用目标坐标作为求解提示。duringQuick 统计求解请求与快览接收窗口重叠的次数。WCS 延时包含节流等待。后续每帧校验、投影与计时均在本机执行。
- quickDrawMs 计时起点是模拟驱动准备发送曝光完成通知，终点是取景器第一次绘制内嵌预览。rawDrawMs 是从同一起点到第一张基于完整 RAW 数据的预览绘制，拖动期间使用降采样纹理。totalMs 还包含等待导星下一帧的计时收尾。gapsOver2s 和 preview over 3s 分别报告导星间隔及快览超标。两份 SHA256 + X-Trans color OK 表示原片哈希及彩色通道通过，另检查日志末尾有无异常。
- 独立导星回归使用端口 17624 上的五个官方模拟驱动和 GSC 星表，运行 adb shell am instrument -w -e blind guide sky.stratum.test/sky.stratum.Probe。此模式只用于专用模拟器。不要对真实观测设备运行。

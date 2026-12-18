# 复现实验

测试专用 Android 15 ARM64 模拟器，2 核、2.5 GB RAM、192 MiB Java 堆，1920×1200。勿在有实机配置或重要拍摄记录的平板运行。测试会重写设置。先按[开发指南](../docs/development/README.md)编译并安装主 APK 和测试 APK。原片不打包，按 samples.csv 核对 SHA-256 后使用。所有回放调用正式的 Rig.shoot、INDI 接收器和图像解码器。测试驱动里 Fuji 是固定的设备别名，数据格式由每次回放决定。

## 数据

- [FLOAT, float-astro.org](https://float-astro.org/learn/data/north-america/) 的 north-america-lights.zip，7 张 ARW，CC BY 4.0。仅提取前部完整条目并校验 CRC。设备时钟不准，拍摄日期不作为判断依据。
- [Tom Davenport / OriginStack](https://doi.org/10.5281/zenodo.23895652) 的 M51，取 Light0005、0008、0015、0017、0021，CC BY 4.0。
- [Matthew Craig](https://doi.org/10.5281/zenodo.3245296) 的 example-thermo-electric.tar.bz2。kelt-16-b-S001-R001-C084-r.fit 与 C125 同系列分别改名 mono084.fit、mono125.fit。CC BY 4.0。
- [DanielLikesDT](https://discuss.pixls.us/t/another-milky-way/52180) 的 DSCF3722.raf 和 [hassec](https://discuss.pixls.us/t/milky-way-post-processing/31905) 的 2022_07_28-0426-0126.NEF（本地名 0126.NEF），CC BY-SA 4.0。广角银河单张。
- raw.pixls.us 的 X-T3 两张白天测试图仅作格式回归，原始链接在 samples.csv。尺寸使用 LibRaw 可见区域。由 0.8 迁移的白天数据与星空回放分开。
- 许可详情见 [CC BY](https://creativecommons.org/licenses/by/4.0/)、[CC BY-SA](https://creativecommons.org/licenses/by-sa/4.0/) 和 [CC0](https://creativecommons.org/publicdomain/zero/1.0/)。

## 回放方法

先在应用中下载完整的 4107 至 4119 索引，或从 data.astrometry.net/4100 导入并对照 app/src/main/assets/indexes.tsv 核对。仪器测试无需外部 INDI，测试 APK 在回环端口模拟命令与 BLOB 数据。安装后的应用本身不监听。双流限速按每 Mbps 一百万 bit/s 计，每批不超过 32 KiB。PHD2 使用宿主机独立连接，没有将 PHD2 遥测经过限速器。

在与实机隔离的主机运行官方 PHD2 2.6.14，使用独立实例参数 -i 19，启用服务器，端口 4418。仅配置 Stratum-Sim，英文 Simulator + On-camera，像元 5.2 µm，焦距 400 mm，校准脉冲 1000 ms。simulation.txt 是本次运行配置摘录。先连接模拟设备，完成校准并停止。外部测试连接模拟器网关 10.0.2.2。禁用接入实机。测试代码会检查方案名和模拟设备名。PHD2 运行日志摘录见 phd2.txt。

在工程目录运行，以下命令中的 data 只放样片，不放索引。首条跑核心矩阵，第二条只看导星输出尺寸。去掉环境变量覆盖项即按全部三档网络、两档导星曝光和 A 至 E 测试。每次自动创建日志目录。R 模式单独测试读取星图、暂停、恢复、抖动、关闭 RPC 套接字并重连。S 模式只拍摄和解析。

```sh
export ANDROID_SERIAL=emulator-5574
OUT=paired SPEEDS=40 PERIODS=500 MODES="C E" REPEATS=3 validation/matrix.sh data/*
OUT=sizes SPEEDS=40 PERIODS=500 MODES="C@1280 C@640 C@320 E" REPEATS=1 validation/matrix.sh data/DSC06490.ARW data/Light0005.fits
OUT=reconnect SPEEDS=100 PERIODS=500 MODES=R REPEATS=1 validation/matrix.sh data/DSC06490.ARW
python3 validation/report.py paired
```

report.py 输出逐帧数据和按轮次汇总。原始日志中的重叠解算使用上一张图，标签为当前拍摄，用 overlap 前缀区分。OVERLAP false 表示拍摄任务先于该次解算结束。quick 为 -1 时没有独立 JPEG，以 raw 计完整显示。unpackMs 是 INDI 接收器结束和文件处理计时，readStatsMs 含 LibRaw 或 CFITSIO 读取、降采样与统计，不可解读为单独的 LibRaw 时间。gaps 是内置曝光开始间隔或 PHD2 GuideStep.Time 差，received 是平板事件到达间隔，单位毫秒。两者的差值只能估计网络及调度抖动，未校准单向延时。cpu 为进程 CPU 毫秒，可能超过墙钟时间。pssKiB 为每帧结束时采样，不保证捕捉瞬时峰值。uiMax 和 over100 由 Window.FrameMetrics 记录，仅代表取景器窗口，不含完整操作流程。

## 参考解算

在另一个 Python 环境安装 numpy、astropy、rawpy、sep、astrometry。工作目录放解算索引，按相机运行 reference.py（Sony）、referencefits.py（Origin）、referencewide.py（广角）。参考流程使用独立读取、2× 降采样和 SEP 提星，允许尺度范围，仅用于交叉核对。它与 Android 同属 Astrometry.net，不构成异构解算器证明。Andor 使用原始 FITS 的 TAN-SIP WCS，比较画面中心、局部像元尺度和方位。统一比较画面上方的方位角，从北向东为正。验收阈值为中心小于 3 角分、尺度偏差小于 3%、旋转误差小于 5°。不把标头、目标、镜头或赤道仪坐标传入 Android 解算器。样片编号按独立文件统计，重复曝光回放只影响计时。

额外的佳能样片来自 [TheJEB 的极光与天线](https://discuss.pixls.us/t/back-again-with-more-antennas-and-aurora/54732)，CC BY-SA 4.0。中心被天线和强光干扰，偏轴参考解外推到中心对截取范围和 SIP 阶数敏感，无法据此确认 3 角分精度。按未核验单列。

实际完成的轮次见 logs/summary.csv。Call、Eall 为 14 张深空文件的配对，按文件类别 ARW、Origin、Andor 排序，每个类别按文件名字典序。Cwide、Ewide 为 X-S10、Z 6。G1280、G640、G320、GE 为输出尺寸对照。C、E 和 C2、E2 为优化前后试验。C20、E20、C100、E100 为其他带宽。Fuji 为 X-T3 白天样片。R 为主机断线恢复。Canon 为 100 Mbps 无导星试拍。执行完整构建后，验证目录里记录了 31 项 JVM / JNI 测试名。验证脚本使用 Python 3，不依赖网络即可重新汇总现有日志。

```sh
python3 validation/report.py validation/logs
python3 validation/dashboard.py validation/logs report.html
```

附带的 0.9-instrumentation APK 只安装到专用模拟器，普通拍摄无需安装。对实际设备使用普通 0.9-arm64 APK。

0.9 最终 APK 的原生库沿用大批量配对回放版本。最终 APK 另测了两张广角样片在内置及 PHD2 模式各三次，以及一张 CR3。默认只给重心匹配可靠的结果计分。统计 17 张独立夜空样片时将 CR3 未匹配计为失败。

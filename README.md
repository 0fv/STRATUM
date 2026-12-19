# STRATUM · 层界

**0.32.14**　·　Android 10+　·　ARM64　·　[English](README_EN.md)

从旧调试版迁移时，请先导出并核验照片和工程。详见[版本记录](CHANGELOG.md)。

[149 个预编译库的对应源码和重新链接说明](THIRD_PARTY.md)。对应源码归档 STRATUM-0.32.14-source-local.zip 与 STRATUM-0.32.14-third-party-local.zip 在本仓库 Releases → v0.32.14 → Assets 同步免费提供。

STRATUM 把天文摄影的采集和后期处理放在同一台手机或平板上。连接局域网内的 INDI 服务器后，可以规划目标、对极轴、导星和拍摄。已有的 FITS 照片可以直接在设备上校准、配准、叠加和精修。

[操作手册（0.32.14）](docs/manuals/MANUAL.md) · [观测向导](docs/manuals/observing.md) · [设备与导星](docs/manuals/GUIDE.md) · [历史手册 PDF（0.28）](docs/manuals/STRATUM%20层界%200.28%20·%20操作手册.pdf) · [版本记录](CHANGELOG.md)

| 深空图像处理 | 本机 Siril 脚本 |
| --- | --- |
| ![模拟相机的深空图像处理结果](docs/images/stack.png) | ![在设备上用 PixelMath 处理 M31](docs/images/siril.png) |

## 第一次使用

- **没有设备**　在应用内使用离线练习模式熟悉界面，或在图库里选择一张 FITS，参考 [Siril 引擎说明](native/siril/README.md) 尝试本机脚本处理。只打开可信的脚本与数据。
- **准备拍摄**　在「设备」连接 INDI，分配主相机与光路。先做一次短曝光，确认图像、存储位置和设备状态，再启动计划。请在现场看护设备。
- **整理素材**　在图库中管理亮场、暗场、平场和偏置帧。更新或卸载应用前先导出原片与工程。

## 构建调试版

使用 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0。配置 `ANDROID_HOME`，用 Android Studio 打开仓库根目录，或运行以下命令。

```sh
./gradlew :app:assembleDebug
```

APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`。首次构建需要下载依赖。仓库内含 ARM64 库和离线资源，常规构建无需桌面 KStars、Siril 或 Git 子模块。全天盲解索引需要另行下载。

## 开发与验证

在 macOS 或 Linux 上安装 CMake、C/C++ 编译器、zlib 开发文件和 Python 3 后，运行 `./tools/verify.sh` 构建调试版并执行主机单元测试。需要外部样本或模拟设备的用例单独运行。

| 入口 | 内容 |
| --- | --- |
| [开发指南](docs/development/README.md) | 构建、主机测试、模拟器与盲解验证 |
| [Android 工程](app/) · [原生代码](native/) | Kotlin、Compose、JNI 和 [Siril 构建方法](native/siril/README.md) |
| [测试素材](fixtures/) · [0.32.14 验证记录](validation/v3214/README.md) | 样本、覆盖范围和待实测场景 |
| [贡献指南](CONTRIBUTING.md) · [安全说明](SECURITY.md) | 提交前检查、隐私与问题反馈 |

## 许可与分发

STRATUM 自有源码采用 [GPL-3.0-or-later](COPYING)。第三方代码、字体、图片和星表各自适用原许可，详见 [NOTICE](NOTICE.md)。

再分发或基于本仓库二次打包前，请核对 [星表与轨道数据](docs/development/redistribution.md)、[Siril 运行库对应源码](native/siril/README.md#第三方组件和许可证) 和 [发布检查清单](docs/development/release.md)。

# STRATUM 0.32.14 对应源码与第三方许可

以下为 0.32.14 版本的源码交付与第三方许可约定。二进制、工程及补充材料应从同一个版本取得。不要用旧 APK、其他标签或滚动镜像代替。

| 位置 | 内容 |
| --- | --- |
| 仓库及 STRATUM-0.32.14-source-local.zip | 安卓工程、原生代码、静态组件源归档、Siril 源归档、脚本、许可证和构建说明 |
| STRATUM-0.32.14-third-party-local.zip | materials 目录，含 Debian 源包、GNU libc 源码、Termux 配方、补丁、Android 源码、星表输入和署名 |
| STRATUM-0.32.14-arm64-local.apk | 与工程对应的 ARM64 安装包 |
| SHA256SUMS.txt | 校验上述文件，解压补充包后再核对其中的 SHA256SUMS.txt 与工程 tools/materials.sha256 |

对外提供时，使用本仓库 Releases → v0.32.14 → Assets 作为统一下载入口。在仓库可获取预编译库的整个期间提供对应源码，不额外收费，无需先购买或安装应用。保持版本永久对应，任何二进制变动都须另发匹配材料。

## 从 APK 文件名找到源码

打开[逐库清单](app/src/main/assets/notices/native-sources.tsv)，按文件名或 SONAME 查找。前 149 个文件位于 app/src/main/jniLibs/arm64-v8a，最后一个由 AndroidX 在构建时带入。APK 中位于 lib/arm64-v8a。安卓端可在「设置 → 开源许可与署名 → 项目、星表与许可证」查看 native-sources.tsv。notice_in_assets 中的感叹号表示压缩包内成员。

- libstratum.so 对应 [native](native/) 和 [44 项构建输入摘要](tools/native-inputs.sha256)。静态链接 LibRaw 0.22.3（本项目选择 LGPL 2.1）、CFITSIO、ERFA、IJG、Astrometry.net、libkd 与 GSL 等。逐项条款见 [NOTICE](NOTICE.md) 及 [static-notices.zip](app/src/main/assets/notices/static-notices.zip)。
- libskyengine.so 对应 [Siril 1.4.5 源归档和构建适配](native/siril/README.md)，包括注释表、独立 ICC 文件和新图标。构建时的五组额外源包由 [build-sources.json](native/siril/build-sources.json) 固定，与下列运行时依赖分开。
- 142 个 Debian 文件对应 103 组源包。逐库清单中的 .dsc 是整套源码的入口，需同时保留同版本的 orig、Debian 补丁或其他配套源文件。全部路径和摘要见 [runtime-sources.json](app/src/main/assets/notices/runtime-sources.json)，原 deb 成员和版权文件见 [runtime-audit.tsv](app/src/main/assets/notices/runtime-audit.tsv)。在隔离的 ARM64 Debian 环境用 dpkg-source -x 解包，按 debian/control 安装构建依赖并用 dpkg-buildpackage -b -uc -us 构建。
- 5 个本地 glibc 文件共用 GNU libc 2.44 源归档，另需 materials/runtime/termux 中的 glibc-packages 配方及 29 个补丁。参见 [GNU libc 构建说明](native/glibc/README.md)。Debian 构建用的启动对象与实际运行的加载器分开管理。
- libandroidx.graphics.path.so 由 graphics-path 1.0.1 AAR 带入。补充包同时提供 JNI 源快照与对应源码 JAR，详见 [Android 依赖清单](app/src/main/assets/notices/android-sources.tsv)。

license_guide 只引导查阅主要条款，斜杠表示存在多类条款，不代表可任选。适用范围由具体源文件、随附的版权与例外声明确定。GCC 运行库例外、libgit2 链接例外及 libcom_err 的具体文件许可分别保留。图片、字体和星表各自适用原许可。项目自身采用 [GPL-3.0-or-later](COPYING)。

## 修改、重链与自行安装

允许用户修改、重新链接以及为调试修改后的库进行逆向工程。在可写副本操作，保留原包用于对照。不需要维护者私钥。下列路径保留原有的 ARM64 接口，安装时使用空白测试设备。不同签名无法覆盖同 ID 安装，不要直接卸载有数据的旧版。

1. 静态替换可解开 native/libraw.tgz，修改源文件后保留 LibRaw-0.22.3 顶级目录重新归档。使用全新构建目录运行 native/build.sh，将替换后的 rawcore 链入 libstratum.so。只改已解压的文件可能被 CMake 重新配置覆盖。
2. 动态替换按 [Siril 构建说明](native/siril/README.md) 重建。可将兼容的 glibc 输出目录传给 STRATUM_GLIBC，或按 [文件映射](native/glibc/README.md) 在测试副本替换对应库。保持 SONAME、依赖 ABI 和系统调用兼容。修改 Debian 包版本时同步调整依赖记录和相关构建输入。
3. 按 [Android 开发指南](docs/development/README.md) 准备 SDK，运行 ./gradlew :app:assembleDebug，使用 adb -s SERIAL install app/build/outputs/apk/debug/app-debug.apk 在空白模拟器安装。发行校验只检查维护者发布物，用户自行构建无需通过这些固定摘要检查。常规构建工具、开发依赖可能需要预装或下载。

参见 [GPLv2 第 3 条](https://opensource.org/license/gpl-2-0)、[GPLv3 第 6 条](https://opensource.org/license/gpl-3-0)、[LGPL 2.1 第 4 和 6 条](https://opensource.org/license/lgpl-2-1) 和 [LGPL 3 第 4 条](https://opensource.org/license/lgpl-3-0)。[交付检查](docs/development/delivery.md)列出验证范围及待完成事项。

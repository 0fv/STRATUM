# Android ARM64 上的 Siril 1.4.5

Siril 主程序由本目录的 `siril-1.4.5.tar.gz` 生成。它来自工作区的同名源码目录，归档时排除了 Git 元数据和 Finder 文件。原目录保持原样。自 0.32.13 起，归档中的八张 CSV 改为[独立生成的注释表](../../fixtures/annotations/README.md)，其余源码不变。编译脚本根据原项目的 Meson 源文件清单，使用 NDK Clang 和 lld 构建 AArch64 GNU ABI 可执行文件。没有从发行版软件包复制 Siril 或 siril-cli。应用运行时不需要网络、电脑、Termux 应用或 root。

## 在 macOS 上重新生成 APK 内的引擎

先按 [GNU libc 构建说明](../glibc/README.md) 生成加载器和四个库。工程归档和审查快照均已包含八张新表，请勿恢复旧表。

已验证的环境使用 Python 3.9、系统 bsdtar、curl、glib-compile-resources 和 Android NDK r27c。以下命令从 STRATUM 根目录开始，在新的临时目录生成中间文件。设置 ANDROID_NDK_HOME 指向 NDK 根目录。仅重新构建 App 可直接使用源码包中已有的 JNI 库和资源。

```sh
set -eu
export STRATUM="$PWD"
export STRATUM_GLIBC="${STRATUM_GLIBC:?Set the directory of the five local ELF outputs}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:?Android NDK r27c}"
mkdir -p "$STRATUM/app/src/main/jniLibs/arm64-v8a"
cd "$(mktemp -d)"
tar -xzf "$STRATUM/native/siril/siril-1.4.5.tar.gz"
export SIRIL_SOURCE="$PWD/siril-1.4.5"
python3 "$STRATUM/native/siril/prepare.py"
python3 "$STRATUM/native/siril/compile.py"
python3 "$STRATUM/native/siril/ship.py"
cd "$STRATUM"
./gradlew assembleDebug
```

- `prepare.py` 仅在构建时下载缺少的开发包、库和许可文件，按 `dependencies.json` 校验 SHA-256。可以预先在构建目录的 deb/ 放置同名归档文件。Debian 软件包取自 2026-12-17 的 arm64 sid 索引，构建所需的开发文件和运行时被分开提取。镜像下架后优先使用清单中记录的包版本及哈希核对存档。
- `compile.py` 在构建目录创建上游代码的符号链接，用相对路径编译。修改上游头文件、资源或构建环境后请使用新目录。生成的 main-cli.c 关闭自动初始化 Python 虚拟环境，启用离线模式，配置本地星表，在 main 入口通过 offline.h 约束创建套接字、连接和启动其他程序。系统拒绝安装过滤器会终止运行。原有 INDI 功能在另一个进程中，不受这个过滤器影响。
- `ship.py` 追踪 ELF 依赖，在 APK 中使用安装器可提取的 libsky*.so 文件名。sonames 表在运行时还原库名。应用使用自带的动态加载器运行 libskyengine.so。GNU ABI 库留在子进程，主进程继续使用 Bionic。打包时保留 ELF，使用提取式安装。设备和系统策略可能限制这一方式。该版本的 CLI 未启用 OpenMP。
- 预置的 SSF 命令索引来自 src/core/command_list.h 的 scriptable 字段。上游 UI 功能、依赖服务的命令及未编译选项并不因此变得可用。光谱数据库源自 tools/spcc 内的离线快照。ship.py 重新生成注释数据并拒绝与新版不同的 CSV。请使用工程归档作为 SIRIL_SOURCE，不要指向保留原表的桌面目录。

## 图像与天文序列

0.32.9 起不定义 HAVE_FFMPEG 和 HAVE_FFMS2。保留 LibRaw、CFITSIO 和 Siril 自有的 SER 读写。STRATUM 图库的 SER 选帧与 FITS 提取独立实现。普通视频序列不再支持。

### 图形与 ICC 数据

2026-12-18 更新了归档中的图像验证图标、色彩配置读取逻辑及设置提示。图标保留原资源路径和 24 × 24 尺寸。色域图沿用 Siril 的 Myndex 版本。许可、改动及来源见工程 `app/src/main/assets/notices/Siril-artwork.txt`，应用中可从「设置 → 开源许可与署名 → Siril 图形与 ICC 色彩配置」直接查看。

原头文件中的 12 份配置逐字节保存在 `app/src/main/assets/siril/icc/`。每次启动引擎时，安卓端独立复制到本次运行的私有目录，并将绝对路径传入 `STRATUM_ICC_DIR`。直接运行重编译的 CLI 时也需设置此变量，指向包含这 12 个文件的目录。个人兼容注释包无需包含任何色彩配置。不要用色彩软件重新保存 ICC 标准文件。可从工程根目录运行以下命令核验原始字节及编译资源。

```sh
(cd app/src/main/assets/siril/icc && shasum -a 256 -c ../../notices/Siril-profiles.sha256)
python3 tools/check_release.py --elf
```

编译器仅使用 dependencies.json 指定的共享库。ship.py 依据 runtime-sources.json 复用 APK 文件名，编号允许有空缺。发现缺失依赖、旧文件或视频库时停止打包。请在干净副本中构建。用 `python3 tools/check_release.py --elf` 复核实际 ELF 的 DT_NEEDED 和 SONAME，需配置 ANDROID_NDK_HOME 或安装 readelf。

## 第三方组件和许可证

Siril 采用 GPLv3，见源码归档内 LICENSE.md、AUTHORS、3rdparty_licenses 和各子项目文件。随 APK 的 assets/siril/notices.zip 包含上游许可、依赖清单、GCC 共用版权信息、Debian 运行库版权声明和通用许可文本。运行时加载器和 glibc 自行从 GNU 2.44 与 [Termux 配方](https://github.com/termux/glibc-packages)构建。源码、修改和构建环境见[本项目构建记录](../glibc/README.md)。

[运行库源码清单](../../app/src/main/assets/notices/runtime-sources.json)按实际打包的 147 个 ELF 文件列出 SHA-256、SONAME 和来源。103 个 Debian 源包按完整版本对应源代码、补丁与 .dsc。加载器和 glibc 单独对应 GNU libc 2.44 与 Termux 构建仓库快照。不要用 Debian 的 libc6 源包替代它们。

在工程根目录用 Python 3.9+ 检查本地补充包。第一个命令核对工程文件，第二个核对解压后的 363 个源码、构建依赖和补丁文件。

```sh
python3 tools/check_release.py
python3 tools/runtime_sources.py /path/to/materials/runtime
```

为第二个命令追加 `--fetch` 会从上游下载缺失或不匹配的文件，校验通过才会写入。镜像可能删除旧版本，请保存已核验的本地副本。该命令不下载 KStars 数据和原始 GSC。

另有链接启动文件、静态库和开发头文件的五个源包。运行库文件已从原始软件包逐一比对。详见[完整对应表](../../app/src/main/assets/notices/runtime-audit.tsv)和[再分发、重新链接及安装说明](../../docs/development/redistribution.md)。本地补充包的历史索引和密钥仅用于复核。完整包仅供本地测试。

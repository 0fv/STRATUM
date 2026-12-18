# 0.32.14 星表和第三方组件核验

2026-12-18 · [发布清单](release.md) · [第三方声明](../../NOTICE.md) · [逐库来源](../../THIRD_PARTY.md) · [验证记录](../../validation/v3214/README.md)

[单提交审查快照与交付步骤](delivery.md) · 完整功能版目前只供本地测试。下列记录区分上游许可、实际文件和已执行的验证。没有为旧数据取得额外授权。

## 离线数据

| 资源 | 来源、处理和分发条件 |
| --- | --- |
| guide.bin | [Astronexus AT-HYG 3.2](https://github.com/astronexus/ATHYG-Database/tree/650346e2bc57f664eb411bc5f44ffd94b8006af2) 的两卷 CSV。按[上游许可](https://raw.githubusercontent.com/astronexus/ATHYG-Database/650346e2bc57f664eb411bc5f44ffd94b8006af2/LICENSE)保留署名和变更说明，派生索引沿用 [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/)。读取赤经、赤纬和星等，排除太阳，量化星等并分区。第二卷没有表头。 |
| orbits.tsv | [JPL SBDB](https://ssd-api.jpl.nasa.gov/doc/sbdb_query.html) 的[彗星查询](https://ssd-api.jpl.nasa.gov/sbdb_query.api?fields=full_name,epoch,q,e,i,w,om,tp&sb-kind=c&full-prec=true)与[双曲线小行星查询](https://ssd-api.jpl.nasa.gov/sbdb_query.api?fields=full_name,epoch,q,e,i,w,om,tp&sb-class=HYA&full-prec=true)，另加 KStars 中保留 JPL 来源标识的 asteroids.dat。采用 [JPL 公开数据说明](https://ssd.jpl.nasa.gov/faq.html)，保留来源和快照，不暗示背书。实时查询会变化，复现时使用随包 JSON。 |
| sky.tsv、stars.bin | KStars 的 OpenNGC.kscat 派生部分按 CC BY-SA 4.0 保留来源和变更记录。stars.dat 的头部载明 Jason Harris 的 GPL 授权。两个数据来源分别保留，详见 [NOTICE](../../NOTICE.md)。 |
| bounds.bin、western.bin、chinese.bin | KStars 的 cbounds.dat 与 Debian 5:3.6.2-3 原始归档相同，按包级 GPL-2+ 单独保留。两个连线层改用 Stellarium v24.4 [Chinese](https://github.com/Stellarium/stellarium/tree/v24.4/skycultures/chinese) 和 [Modern](https://github.com/Stellarium/stellarium/tree/v24.4/skycultures/modern) 的线定义，结合 AT-HYG，按 CC BY-SA 4.0 提供。[原始输入](../../fixtures/constellations/)和[转换记录](../../app/src/main/assets/notices/Sky-layers.txt)保留来源、改动及署名。 |
| M31 练习图 | 使用 [生成脚本](../../tools/practice_field.py)从已署名的 AT-HYG 索引投影星点，合成噪声及光斑。三个 FITS 和画面内的星场按 CC BY-SA 4.0 提供，详见 [NOTICE](../../NOTICE.md)。 |
| 全天照片、SPCC、盲解 | 署名、来源、转换方法见 [NOTICE](../../NOTICE.md)。Astrometry.net 大型索引和 Gaia XP 仍由用户单独提供。 |

此前的 GSC 派生索引涉及 [MAST 非商业和相同方式共享条款](https://archive.stsci.edu/publishing/data-use)。[MPC 历史分发政策](https://tamkin3.eps.harvard.edu/iau/CatalogueDistPolicy.html)不足以确认旧整表可随软件分发。新构建不再读取这两个输入。用户仍可自行导入轨道文件。0.32.10 已替换练习样片、相关手册图片并移除盲解归档中的演示素材。外部模拟驱动仍可使用本机 GSC。不要将这些外部模拟器产生的旧素材复制回当前快照。

**不要直接公开现有 main 分支或旧标签。** 旧标签和 0.32.7 归档保留了原数据，当前开发根仍含第一阶段更新前的素材。未来若公开，先复核当前源码快照、测试素材和交付清单，再从核准的快照单独建立公开历史。保留本地原历史。

## 复核下载材料

将同版补充包解压到工程外。以下命令在工程根目录运行，要求 Python 3.9+、gpgv。ELF 检查使用 Android NDK 的 llvm-readelf 或系统 readelf。原包比对还需支持 ar 和 xz 的 bsdtar，macOS 系统 tar 可用。

```sh
set -eu
m=/path/to/materials
(cd "$m" && shasum -a 256 -c SHA256SUMS.txt)
python3 tools/check_catalogues.py "$m/catalogues"
python3 tools/runtime_sources.py "$m/runtime"
python3 tools/audit_runtime.py "$m/runtime"
python3 tools/check_origins.py "$m/runtime"
python3 tools/audit_termux.py "$m/runtime" --patch
python3 tools/android_sources.py "$m/android"
python3 tools/check_release.py --elf
```

[星表输入](../../tools/catalogue-inputs.sha256)与[输出](../../tools/catalogue-outputs.sha256)分别固定。检查程序在临时目录重建七份数据和 satellite.cpp。为避免把旧资源带回包内，请保留检查。版本升级时重新审查来源再更新摘要。

### 0.32.11 新增的核验材料

在应用「设置 → 开源许可与署名」中离线查看。工程中的 [Build-credits.txt](../../app/src/main/assets/notices/Build-credits.txt) 记录本版沿用的源码改动，随包提供上游原始声明和重建步骤。

- [静态组件清单生成器](../../tools/static_notices.py)从随工程保存的上游归档读取原文。覆盖 DA3D、去卷积、Drizzle、TinyExpr、kplot、HTMesh、librtprocess、HEALPix、LCMS、guidedfilter、DCB、X3F、QFITS、FreeBSD 辅助代码等。部分仅存在于源码包中。另补 [LibRaw 中 Adobe 代码的 MIT 文本](../../app/src/main/assets/notices/LibRaw-Adobe-MIT.txt)和 [HTMesh 的 BSD 三条款](../../app/src/main/assets/notices/HTMesh-BSD-3-Clause.txt)，署名来自原始 COPYRIGHT、SPDX 头和 KStars 许可模板。
- [静态声明包](../../app/src/main/assets/notices/static-notices.zip)的 catalogues.tsv 固定边界、两份连线文件及其许可和八张 Siril 注释表。运行 [sky_layers.py](../../sky_layers.py) 时传入补充包 catalogues/athyg/data 目录。
- 保留 [KStars 旧版署名](../../app/src/main/assets/notices/KStars-cultures.txt)以供追溯。当前不再引用旧 clines.dat、namedstars.dat 和 unnamedstars.dat。此前两份二进制恒星输入与 Debian 3.6.2 对应文件不同，不再将该包作为这两份文件的证明。
- [声明摘要](../../tools/notice-files.sha256)涵盖 APK 中的许可、字体和运行库声明。更新上游时先核对条款和署名，必要时用 `python3 tools/static_notices.py --write` 再生成，并对照差异更新摘要。校验器会重读原始归档和 APK 资源。

### Siril 和原生库

- [对应表](../../app/src/main/assets/notices/runtime-audit.tsv)逐库列出 APK 文件名、SONAME、源码版本、原包哈希、包内成员、版权文件和 ELF 哈希。版权路径相对于 APK 内 assets/siril/notices.zip。五个 GCC 运行库共用 gcc-17-base 声明。不能把整个源包出现的第一条许可证直接套用到所有文件。例如 libcom_err 应查 lib/et 子目录的条款。
- 动态依赖对应 103 个 Debian 源包和 Termux glibc 2.44。另有[五个构建源包](../../native/siril/build-sources.json)，包括链接启动对象、libgcc.a、libc_nonshared.a 使用的 GCC 15 与 Debian glibc 2.43。后者与安卓端实际加载的 glibc 2.44 分开记录。GNU libc 原始许可与 NDK 工具链声明见 APK 内 assets/notices/native-notices.zip。
- [离线审计](../../tools/audit_runtime.py)使用固定摘要的公钥验证 Debian 的 InRelease、Packages、Sources 和 .dsc。历史签名索引只用于离线验证，可独立对照 [Debian 官方密钥](https://ftp-master.debian.org/keys.html)。GNU 源码和 Termux 适配源码另以 SHA-256 固定。
- 执行 [Siril 构建步骤](../../native/siril/README.md)后，可给 audit_runtime.py 追加 `--cache 构建目录`，从 deb/ 逐项比对 142 个 Debian 运行库。另五个库通过本地编译记录验证。

### 本地编译的 GNU libc 2.44

0.32.12 已去掉对预编译 Termux glibc deb 的依赖。以 GNU libc 源码和 [Termux 适配代码](https://github.com/termux/glibc-packages/tree/75fa9e0c051e82221e0b957ac1967a215f6b5080/gpkg/glibc)为输入。两次断网构建的 5 份 ELF 与工具版本文件逐字节相同。详见[构建与修改步骤](../../native/glibc/README.md)。验证新产物可用 `python3 tools/audit_termux.py "$m/runtime" --build "$out"`。

runtime/evidence 仍保留 0.32.11 比对过的上游历史材料。三个配方快照的 gpkg/glibc 下 54 个文件相同。[历史构建记录](https://github.com/termux/glibc-packages/actions/runs/31830487126)没有可核对的制品。本版不再将该记录作为 APK 中五个库的来源。实际使用的脚本与工具版本在 runtime/build-glibc 和工程 native/glibc。

### Siril 的八张注释表

0.32.13 起使用[独立数据与生成脚本](../../fixtures/annotations/README.md)。八张表保留 Siril 需要的文件名、表头和字段单位。源归档与应用资源同时替换。运行 `python3 tools/siril_tables.py` 可离线重算并逐字节核对两份结果。打包和审查快照执行同一检查。署名和变更说明见 [Siril-annotations.txt](../../app/src/main/assets/notices/Siril-annotations.txt)，新编数据按 CC BY-SA 4.0 共享，Siril 代码保留 GPL。

0.32.12 及旧版中的八张原表与 [Debian Siril 源归档](https://deb.debian.org/debian/pool/main/s/siril/siril_1.4.5+ds.orig.tar.bz2)一致。Debian 包级声明不能单独确认编表方的权利。[旧摘要](../../tools/siril-tables.sha256)仅用于回归检查和阻止误打包。check_origins.py 的可选原始资料比对只用于历史追溯。新版本不再下载、恢复或分发原表。

### Android 依赖

[59 个实际解析的构件](../../app/src/main/assets/notices/android-runtime.tsv)按坐标去重，含文件名、SHA-256 和 POM 声明。Guava 的 listenablefuture 继承父 POM，原始文件在 assets/notices/android-notices.zip。校验器另核对 AndroidX graphics-path 的 ARM64 库。声明为 [Apache 2.0](https://www.apache.org/licenses/LICENSE-2.0)，应同时保留原有版权及适用的 NOTICE。重新解析时在工程副本中运行以下命令，日志含本机路径，请勿随包提供。

```sh
./gradlew -I tools/runtime_records.gradle :app:runtimeRecords > build-runtime.log
python3 tools/android_notices.py build-runtime.log
git diff -- app/src/main/assets/notices
```

补充包 android 目录保留 [59 个同版本源码 JAR](../../app/src/main/assets/notices/android-sources.tsv)。activity-ktx、collection-ktx、lifecycle-common-java8、lifecycle-runtime-ktx-android 和 lifecycle-viewmodel-ktx 的源码 JAR 没有 Java 或 Kotlin 文件，按原样保留。另按 [AndroidX 官方版本记录](https://developer.android.com/jetpack/androidx/releases/graphics)取得 [graphics-path 1.0.1 的源码树](https://android.googlesource.com/platform/frameworks/support/+/8a05a22af450d589ef911d772a001a49dcb05b71/graphics/graphics-path)，包括 CMake 和 C++。4 个 Kotlin 文件与 Google Maven 源码包一致。运行 android_sources.py 时默认离线，附加 --fetch 可重取缺失的归档。源码 JAR 未涵盖每个上游工程的完整构建环境。

## 接收者如何修改、重新链接和安装

允许为自身使用修改库，并为调试这些修改进行逆向工程。先解压工程到新的可写目录，原始归档保留作比对。无需项目正式私钥。请只在自己的空白测试设备上安装自行签名的副本。

1. LibRaw 等静态组件按 [NOTICE](../../NOTICE.md)替换源码，配置 ANDROID_NDK_HOME 指向 r27c，运行 `./native/build.sh` 重新链接 libstratum.so。Siril 主程序按[原生构建说明](../../native/siril/README.md)重新编译。若仅替换动态库，按对应表找到相同 ABI、SONAME 和符号版本的 ARM64 GNU/Linux 库，例如 libz.so.1 对应 libsky009.so，将新文件覆盖工程副本 app/src/main/jniLibs/arm64-v8a/ 下的对应文件。
2. 若新增或移除依赖，更新 dependencies.json 和构建输入，重跑 prepare、compile、ship 并更新许可。对 Debian 单库可在匹配的隔离 ARM64 构建环境中用 `dpkg-source -x package.dsc` 解包，安装源包声明的构建依赖后执行 `dpkg-buildpackage -b -uc -us`。GNU libc 使用工程 native/glibc/build.sh 和补充包里的原始适配代码。不要用宿主机库直接替换。
3. 安装 JDK 17、Android SDK 35 和 Build Tools 35.0.0，执行 `./gradlew :app:assembleDebug`。用 `adb -s SERIAL install app/build/outputs/apk/debug/app-debug.apk` 安装到指定空白测试设备。无需通过维护者的发行哈希检查。不同签名无法覆盖已安装的同 ID 应用，勿直接卸载有数据的版本。可用图库和本机 Siril 处理合成 FITS 复测。

## 对外提供前

- 按 [GPLv3 第 6 条](https://opensource.org/license/gpl-3.0)、[LGPLv2.1 第 6 条](https://opensource.org/license/lgpl-2-1)与 [LGPLv3 第 4 条](https://opensource.org/license/lgpl-3-0)复核交付方式。若提供下载，在同一入口无额外费用提供匹配的工程源码、源包及补丁、构建和安装材料、校验和，并实测外部人员可以取得及使用。保留修改和调试权利。仅提供指向滚动镜像的链接不能保证版本可得。
- 0.32.9 关闭 Siril 的 FFmpeg 与 FFMS2 支持，移除其专属运行库、开发包和补充包源文件。对比 0.32.8，视频依赖检查结论只适用于新包。Siril 上游源码归档仍保留条件编译的源文件。
- 核对独立数据层、旧素材、Termux 构建来源以及各组件特例。保留所有署名与原许可。当前自动检查验证文件及版本，不签发法律授权。

## 当前边界

八张旧表不属于当前交付材料。没有向原编表方申请额外权利，旧版 APK、含原表的归档及原 Git 历史仍保留在本地。0.32.13 曾在本机核验。0.32.14 尚未生成正式安装包，也没有对外分发或验证远程下载。

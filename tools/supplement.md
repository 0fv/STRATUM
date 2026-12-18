# STRATUM 0.32.14 源码补充包

与同版源码、APK 和校验和一并保存。组件适用各自许可，复现方法见工程 docs/development/redistribution.md。

- catalogues 保留 AT-HYG 3.2、JPL 及 KStars 的输入和署名。星座连线使用 Stellarium v24.4 和 AT-HYG 3.2。边界和连线输入在工程 fixtures/constellations。
- runtime 提供 147 个动态运行库及构建依赖对应的 108 个 Debian 源包、Termux 配方和 GNU libc。包括来源索引与公钥。原始签名索引覆盖整套上游软件仓库，仅用于离线验证，不代表其中的全部包都已安装。Siril、LibRaw、CFITSIO 等源码在工程 native 目录。
- notices 保存许可证、运行库来源与 Android 依赖清单。根目录另有 NDK r27c 声明。
- 本目录执行 shasum -a 256 -c SHA256SUMS.txt 可逐项校验。

- android 含 59 个同坐标源码 JAR 与 graphics-path 的 AndroidX 源码快照。仅元数据的兼容包和核对方法见工程文档。
- runtime/build-glibc 含 GNU libc 自建脚本、工具版本与产物摘要，runtime/termux 含 GNU 源码和适配补丁。runtime/evidence 仅作上游历史比对。当前 APK 不使用来自 Termux deb 的二进制。
- 八张注释表由工程 fixtures/annotations 和星图数据独立生成，随 APK 和工程源码提供。见 notices/Siril-annotations.txt。原始八张表不在本包和本版工程内。
- 第三方代码和数据保留原许可，未授权分发的内容不得公开。

请同时保留 STRATUM-0.32.14-source-local.zip 与 STRATUM-0.32.14-third-party-local.zip。THIRD_PARTY.md 说明重建方法，notices/native-sources.tsv 对应 149 个仓库库文件和 1 个来自 AndroidX 的库。解压后进入 materials 目录即可运行 shasum -a 256 -c SHA256SUMS.txt。

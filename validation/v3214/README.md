# STRATUM 0.32.14 本地验证记录

2026-12-18 · 本记录区分已完成的单项核验、主机自动化测试和待实机验证项。

## 已完成

- 在独立目录使用 NDK r27c 和工程源文件重建 libstratum.so。SHA-256 为 254e36f962bb9874ee2f825b9181a2b94515d57dcb77882c110d58c26b57390d，与现有原件相同。
- Siril 使用随工程的 1.4.5 源归档与本地缓存的开发包，按 dependencies.json 逐项检查后构建 292 个源文件。输出 SHA-256 为 48541779860635f3cf5397b66da3672f99996319d71f9fff57e374946eae27e6，与现有引擎相同。
- 使用补充包内 GNU libc 和 Termux 配方，在无网络、无额外能力的 ARM64 容器中编译。五个原始 ELF 和 toolchain.tsv 均与 [构建记录](../../native/glibc/SHA256SUMS)一致。
- 仅在临时副本修改了 LibRaw 构造函数并重新链接 JNI，修改了 glibc 的发行标识，修改了 Siril 启动代码以读取该标识。三项均生成了不同的测试二进制。没有把标记写入工程运行库。
- 逐库映射覆盖 149 个仓库文件和 AndroidX graphics-path。对照本地上一阶段补充包，流式预检 494 项输入，未写出新补充包。其余 Debian 运行库保留固定版本、原 deb 成员、源码与许可记录，未逐包重编译。
- 运行 `python3 tools/check_docs.py`（518 条本地链接）、`python3 tools/check_release.py --elf`（147 个运行库 ELF 闭包）、`python3 tools/siril_tables.py`、`python3 tools/release_set.py --base ...` 与 `./tools/verify.sh --offline`（主机 JNI 构建、Debug APK 编译与 228 项主机单元测试通过，11 项外部样本用例跳过）。

## 暂停与后续验收

替换版调试 APK 在 Gradle 编译期间停止，未验证自签安装、LibRaw 运行日志和 glibc 运行标识。恢复时需在隔离副本重做替换，按 [对应源码与重新链接说明](../../THIRD_PARTY.md) 安装，在空白 ARM64 测试环境检查实际加载，并重新运行 FITS、真实 RAW、SER、Siril 脚本和星表回归。勿用修改版覆盖有数据的设备。当前没有 0.32.14 正式签名包或已对外发布的下载地址。

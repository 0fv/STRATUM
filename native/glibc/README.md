# Android 上运行 Siril 的 GNU libc 2.44

0.32.12 起，STRATUM 自行编译五个 ARM64 文件，不再从 Termux 的二进制 deb 提取。Termux 仍提供 Android 适配代码。构建使用 GNU 源码和 glibc-packages 的 gpkg/glibc 目录，包含原作者修改、29 个补丁及额外的 Android 支持文件。实际命令见 [build.sh](build.sh)，保留原始上游许可证。只在独立的 GNU 子进程中使用。

## 从对应源码重新构建

在工程根目录运行。需要 ARM64 Linux 容器环境，主机可为 Apple Silicon。首次准备编译镜像需要访问 Debian。补充包解压后，将 m 指向 materials 的绝对路径。源包有两个固定 SHA-256，脚本先检查再解压。编译采用独立工作目录，不挂载工程、宿主系统或密钥。

```sh
set -eu
m=/path/to/materials
out=$(mktemp -d)
docker build --platform linux/arm64 -t stratum-glibc:rebuild - < native/glibc/Dockerfile
docker run --rm --network none --cap-drop ALL --security-opt no-new-privileges \
  --platform linux/arm64 --user "$(id -u):$(id -g)" -e JOBS=5 \
  -v "$m/runtime/termux:/sources:ro" -v "$PWD/native/glibc/build.sh:/build.sh:ro" \
  -v "$out:/out" stratum-glibc:rebuild bash /build.sh
python3 tools/audit_termux.py "$m/runtime" --build "$out"
export STRATUM_GLIBC="$out"
```

非 root 的容器用户必须能读取挂载的脚本和源包并写入输出目录。这里使用当前用户的 UID 和 GID。本次验证在可读的临时源包副本上使用 UID 65534。

[Dockerfile](Dockerfile)固定 Debian trixie-slim 多架构镜像摘要。编译工具的安装来源会更新。[toolchain.tsv](toolchain.tsv)记录实测的完整包版本。如果后续镜像中的版本变化，请按清单在隔离环境从 Debian 快照恢复当时的工具，或独立验证新输出。两次实测分别使用 6 和 5 个并行作业，输出均匹配 [SHA256SUMS](SHA256SUMS)。复现范围限定在记录的工具环境。

## 修改和替换

按 [Siril 重建步骤](../siril/README.md) 使用 STRATUM_GLIBC。也可在可写工程副本里按下表逐一替换 app/src/main/jniLibs/arm64-v8a 下文件，自行调试签名。加载器、libc 和相关库须使用相容的版本。更换源码时请在自己的构建脚本中更新输入摘要。发行版校验会拒绝修改后的摘要，不影响自行构建调试版。

| 产物 | APK 文件 |
| --- | --- |
| ld-linux-aarch64.so.1 | libskyld.so |
| libc.so.6 | libsky003.so |
| libm.so.6 | libsky007.so |
| libresolv.so.2 | libsky058.so |
| libmvec.so.1 | libsky121.so |

[运行库清单](../../app/src/main/assets/notices/runtime-audit.tsv)中 stratum-glibc 的 package_sha256 指向本目录 SHA256SUMS 的摘要，member 为构建输出名，library_sha256 为该文件的实际摘要。发行包还保留相同的脚本、工具版本和摘要。

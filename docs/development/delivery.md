# 0.32.14 本地交付与独立源码

当前仓库包含 0.32.14 源码与[逐库对应说明](../../THIRD_PARTY.md)。本地已于 2026-12-19 基于提交 `0dd88e1` 在 `dist/0.32.14-local/` 生成并校验正式签名 APK、完整源码 ZIP 与新版补充 ZIP（详见[本地验证记录](../../validation/v3214/README.md)），但尚未在空白 ARM64 设备/模拟器完成安装验收，也未对外发布公开下载地址。上版签名 APK 和上版补充包保持原样，不可把上版改名为本版。

## 不构建、不写出归档的检查

在仓库根目录运行。Python 3.9+，ELF 核验使用 NDK llvm-readelf 或系统 readelf。base 为本地保留的上一阶段补充包路径，无需解压；此过程不会下载或上传文件。

```sh
base=dist/artwork-local/STRATUM-third-party-artwork-local.zip
python3 tools/native_inventory.py
python3 tools/release_set.py --base "$base"
```

- [逐库清单](../../app/src/main/assets/notices/native-sources.tsv)覆盖 149 个工程文件和 1 个 AndroidX 文件。二进制摘要按实际 ELF 计算，.dsc 摘要用于定位对应源包，完整文件摘要在 [materials.sha256](../../tools/materials.sha256)。源包升级要复核 [版本许可表](../../tools/native-licenses.tsv)和文件级版权记录。
- 静态输入、脚本或原生库改变时，先确认授权和源码重建结果，再运行 `python3 tools/native_inventory.py --write`。复核差异并更新 notice-files.sha256 与 materials.sha256。校验器不会替维护者自动采信新版本。常规 CI 通过 check_release.py 检查这些记录。
- 补充包预检逐个核对文件。0.32.14 共 494 项，451 项复用原包，43 项由当前工程提供，包括说明、第三方索引、声明与构建清单。只按清单复制已固定摘要的内容，忽略旧包其他文件。无基包时仍可运行 inventory 检查，不能据此声称已具备完整交付材料。

## 独立快照

本机开发分支及历史标签保留旧数据。核准时对待发行工作树单独生成无父提交快照，不合并或推送旧历史。快照不收录 dist、本地 KStars、桌面 Siril、个人兼容数据、私钥或构建目录。用 `git rev-list --count HEAD` 检查首次独立交付只有一个根提交。检查提交及文件清单后再按[发布清单](release.md)在干净副本操作。可用 `python3 tools/export_review.py /path/to/new-review.bundle` 另行创建单提交审查包。此命令需额外空间，且会创建新的提交 ID。

## 发布验收

正式 APK、工程源码 ZIP、补充 ZIP、THIRD_PARTY.md 和 SHA256SUMS.txt 应在同一版本入口提供。发布前核实文件无额外费用可取得、地址指向固定版本、外部接收者可重建、重新链接、自签及安装。未确认公开地址前不得声称已可下载。不要使用 latest 替代固定版本，也不要把正式签名材料、旧源码包或整个 dist 目录作为附件。

取得补充包后核对外层及内层 SHA-256 清单，再按[再分发核验](redistribution.md)复查签名索引、源包、静态组件和数据。检查结果只覆盖特定版本。已完成和暂停的项目见[本地验证记录](../../validation/v3214/README.md)。

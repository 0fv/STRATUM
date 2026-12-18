# 发布检查清单

[项目首页](../../README.md) · [版本记录](../../CHANGELOG.md) · [开发与验证](README.md)

**当前只供本地测试。** 先看[星表与再分发核验](redistribution.md)。旧标签保留历史数据，开发分支的根也含更新前的图形资源。只对外提供经核准的独立快照。

## 私有仓库首次同步前

- [ ] 确认目标仓库的归属、可见性与成员权限。用 `git remote -v` 查看实际目标，用 `git log --all --format='%h %ae %ce'` 检查待上传历史的邮箱。
- [ ] 运行 `git fsck --full`、`python3 tools/check_docs.py` 和 `./tools/verify.sh`。记录被跳过的用例和需要的外部资源。
- [ ] 核对拟上传的分支和标签。检查新增的二进制文件、日志与截图，排除凭据、个人路径、设备标识和实际观测位置。
- [ ] 使用 Git 推送仓库。首次远端运行后检查 [Android 工作流](../../.github/workflows/android.yml) 的日志。该流程不发布 APK 或创建版本。

## 公开仓库或分发安装包前

- [ ] 执行 `python3 tools/siril_tables.py` 并核验[八张注释表的来源](../../fixtures/annotations/README.md)。仅使用[独立审查快照](delivery.md)，排除旧版原表和历史包。
- [ ] 用同版补充包复核 AT-HYG、JPL、KStars 及七份派生资源。核对历史样片、截图和归档中[旧 GSC 数据](https://archive.stsci.edu/publishing/data-use)的使用条件。
- [ ] 按 [第三方声明](../../NOTICE.md) 和 [Siril 构建说明](../../native/siril/README.md) 核对预编译组件的对应源码、补丁、构建方式、许可证及稳定获取途径。
- [ ] 核对 [应用版本](../../app/build.gradle)、应用内声明与升级路径。用受保护的正式证书签名，验证证书指纹和数据迁移。旧版调试签名安装包只用于本地验证。
- [ ] 从确认过的提交重新生成 APK 及源码包，复核压缩包、原生库和日志中的个人路径。旧工作区保留的 0.32.6 历史包不作为公开发布物。
- [ ] 核对版本说明、测试设备与限制，生成 SHA-256 校验和。发布时让版本标签、源码与安装包指向相同提交。

## 0.32.14 本地签名与校验

以下命令仅在有足够空间并决定恢复构建后执行。使用已确认的独立快照、干净检出目录和新的输出目录。需 JDK 17、SDK 和 Build Tools 35.0.0、NDK r27c。先运行[只读预检](delivery.md)。正式密钥和口令文件必须位于仓库外，权限 0600，签名脚本会核对证书指纹。勿上传密钥、口令、测试签名或 R8 映射。

```sh
set -eu
test -z "$(git status --porcelain)"
test "$(git rev-list --count HEAD)" = 1
base=/absolute/path/to/STRATUM-third-party-artwork-local.zip
out=dist/0.32.14-local
mkdir -p dist
mkdir -m 700 "$out"
python3 tools/check_docs.py
python3 tools/release_set.py --base "$base" --write-to "$out"
./gradlew :app:assembleRelease
./tools/sign_release.sh app/build/outputs/apk/release/app-release-unsigned.apk "$out/STRATUM-0.32.14-arm64-local.apk"
git archive --format=zip --prefix=STRATUM/ -o "$out/STRATUM-0.32.14-source-local.zip" HEAD
cp THIRD_PARTY.md "$out/"
(cd "$out" && shasum -a 256 *.apk *.zip THIRD_PARTY.md > SHA256SUMS.txt)
python3 tools/release_set.py --verify "$out"
```

校验会核对文件名、版本、证书、APK 内容、工程 ZIP 的提交标识和逐文件内容，以及补充包全部文件的摘要。只有通过验收且完成实际安装和替换测试后，再判断是否对外提供。保留独立备份和第三方原有权利。详见 [Android 应用签名](https://developer.android.com/studio/publish/app-signing)。

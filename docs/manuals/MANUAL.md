# STRATUM · 层界 0.32.14 操作手册

[项目首页](../../README.md) · [English README](../../README_EN.md) · [观测向导](observing.md) · [设备与导星](GUIDE.md) · [0.28 历史手册 PDF](STRATUM%20层界%200.28%20·%20操作手册.pdf)

本手册涵盖 STRATUM **0.29 至 0.32.14** 的主要功能与操作说明，配合 [0.28 操作手册 PDF](STRATUM%20层界%200.28%20·%20操作手册.pdf)、[观测向导](observing.md) 与 [设备与导星指南](GUIDE.md) 使用。

---

## 1. 本机 Siril 1.4.5 图像处理引擎

在深空工程界面打开 **Siril 1.4.5 · SSF** 面板，可直接在本机离线运行 Siril 脚本，无需联网、电脑、Termux 或 root。技术与构建细节见 [Siril 引擎说明](../../native/siril/README.md)。

### 五种输入模式
- **单帧（Frame）**：将当前选中的 FITS 映射为 `input.fit`，适合快速运行 PixelMath 或单帧脚本测试。
- **图库（Files）**：批量传入图库中已选文件并保留原文件名。
- **工程（Project）**：自动按当前组已选亮场（`lights`）与工程内已选校准帧（`darks`、`biases`、`flats`、`darkflats`）组织工作目录。
- **B G R**：将选定的三通道单色帧传入通道合成脚本。
- **手机目录（Folder）**：通过 Android 系统目录选择器授权外部目录并按相对路径复制；本地星表可放在 `catalogues/` 子目录下。

### 内置模板与命令检索
应用内置 6 个 `.ssf` 脚本模板，可在面板点「模板」直接载入：
- `Mono_Preprocessing.ssf` — 单色相机校准与叠加预处理
- `OSC_Preprocessing.ssf` — 彩色相机（OSC）标准预处理
- `OSC_Preprocessing_BayerDrizzle.ssf` — 彩色相机 Bayer Drizzle 预处理
- `OSC_Extract_Ha.ssf` — 双窄带提取 Hα 通道
- `OSC_Extract_HaOIII.ssf` — 双窄带提取 Hα 与 OIII 通道
- `RGB_Composition.ssf` — R/G/B 通道合成

此外支持：
- 点「打开 .ssf」载入外部脚本（上限 1 MiB，仅打开可信脚本）。
- 点「命令」按关键字检索内置源码命令表（如 `pm`、`seqapplyreg`、`platesolve` 等）并点击追加。
- 如已配置 Gaia XP 分区，可勾选「附加已选 Gaia XP 分区」供脚本使用。
- 支持使用独立构建的八张离线注释表与 12 份独立 ICC 色彩配置；如确有个人兼容需求，可在命令面板临时挂载自有旧注释表并随时一键恢复内置表。

---

## 2. SER 天文序列选帧与提取

STRATUM 独立实现了天文 SER（`LUCAM-RECORDER`）序列读取与清晰度选帧，不依赖 FFmpeg：
- 支持 8 位 / 16 位单色、RGB/BGR 及 Bayer（`RGGB`、`GRBG`、`GBRG`、`BGGR`）格式，单帧上限 32 MiB。
- 按隔像素梯度估计清晰度（避免把 Bayer 彩色阵列误判为纹理），在设定帧数范围内自动保留最清晰的若干帧并导出为标准 FITS（附带 `BAYERPAT`、`SERFRAME`、`SERBITS` 等头信息），供后续校准或叠加使用。

---

## 3. Gaia XP 光谱库与 SPCC 响应曲线

在深空处理设置中可配置本地 Siril Gaia XP 分区（`.dat`）与光学响应参数：
- 支持选择单色或彩色传感器响应曲线（`MONO_SENSOR` / `OSC_SENSOR`）、滤镜（`MONO_FILTER` / `OSC_FILTER`）、低通滤镜（`OSC_LPF`）与白平衡参考（`WB_REF`）。
- 直接流式读取打包的 701 字节 Gaia XP 记录，无需将整个天区分块一次载入内存，适合移动端离线运行。

---

## 4. 科学处理面板：去畸变拼接与时序测光

在深空工程中打开科学处理面板，可使用两项专项功能：

### 去畸变与拼接（TAN / SIP mosaic）
- 使用工程内所有组的已选亮场（1–32 张），要求带 `TAN` 或 `TAN-SIP` 世界坐标（WCS）的线性单色或 RGB FITS。
- 建议先完成校准并匹配背景；单张输入可用于几何去畸变，多张输入按边缘羽化宽度（1–512 px）拼接生成新的 FITS。

### 时序测光（Light curve）
- 在参考帧上先点击目标星，再点选 1–10 颗比较星。
- 使用当前组已选单色帧或 RGB 绿通道，执行恒星配准，以可调孔径半径（2–40 px）和 2–3 倍孔径的天空背景环计算相对星等变化（Δ mag）。
- 测量完成后显示光变曲线图，并支持导出为标准 CSV 文件。若部分帧缺少 `DATE-OBS` 头字段，会以文件时间回退并明确标注。

---

## 5. 轨道目标、彗星与卫星过境

- 内置 AT-HYG 3.2 恒星表、Stellarium v24.4 中西星座连线与 NASA/JPL SBDB 轨道快照。
- 支持导入外部轨道文件（最大 12 MB，支持 `.gz` 压缩）：
  - **TLE 文本**与 **OMM JSON**（人造卫星过境预报）
  - **MPC / 小天体 JSON**（彗星与小行星即时历表计算）
- 若赤道仪驱动开放 `SAT_TLE_TEXT`、`SAT_PASS_WINDOW`、`SAT_TRACKING_STAT` 和 `TELESCOPE_ABORT_MOTION`，且应用站点与赤道仪 `GEOGRAPHIC_COORD` 一致（偏差小于 0.05°）、气象安全、未停放且未导星，可在安全高度窗口内发起卫星过境跟踪。

---

## 6. 赤道仪手动控制与限位保护

在赤道仪控制面板可使用按住点动（Hold-to-slew）方向键：
- 支持按当前驱动速度档位手动微调四向，可独立设置南北 / 东西按键镜像翻转（按赤道仪设备分别记住）。
- 触发机械高度或时角限位时自动禁用越界方向。
- 仅在驱动提供可编辑 `TELESCOPE_ABORT_MOTION` 且未处于导星状态时启用；手指移出按钮、窗口失去焦点或应用切到后台时会自动松手并发送停止运动指令。

---

## 7. 开源许可与离线署名浏览

在 **设置 → 开源许可与署名** 可完全离线查阅：
- 项目声明、星表来源与通用许可证（`NOTICE.md`、`COPYING`、`LICENSE.LGPL`、`Siril-artwork.txt`）
- 内置算法与星表来源、Siril 与 147 个运行库版权、NDK 与自编译 GNU libc 2.44、Android 依赖及字体许可。
- 逐库对应源码与重新链接说明另见仓库 [THIRD_PARTY.md](../../THIRD_PARTY.md)。

---

## English Summary (0.29–0.32.14)

This manual covers features added since the [0.28 PDF manual](STRATUM%20层界%200.28%20·%20操作手册.pdf):

- **On-device Siril 1.4.5 engine**: Open **Siril 1.4.5 · SSF** inside a deep-sky project to run offline `.ssf` scripts without a PC, Termux, or root. Supports 5 input modes (single Frame, Gallery Files, Project lights + calibration frames, B/G/R channels, or an external Android Folder), 6 built-in `.ssf` templates (`Mono_Preprocessing`, `OSC_Preprocessing`, `OSC_Preprocessing_BayerDrizzle`, `OSC_Extract_Ha`, `OSC_Extract_HaOIII`, `RGB_Composition`), PixelMath, and a searchable source command registry. Uses 8 independently rebuilt annotation tables and 12 standalone ICC profiles.
- **SER frame selection**: Native `LUCAM-RECORDER` SER reader (8/16-bit mono, RGB/BGR, Bayer; up to 32 MiB/frame) that scores frame sharpness and extracts the sharpest frames to FITS.
- **Gaia XP & SPCC response curves**: Stream local Siril Gaia XP `.dat` tiles with configurable sensor, filter, LPF, and white-balance reference curves.
- **Science tools**:
  - **TAN / SIP mosaic**: Rectify a single frame or feather-stitch 1–32 calibrated, background-matched linear FITS frames with TAN or TAN-SIP WCS.
  - **Light curve photometry**: Pick a target star and 1–10 comparison stars on the reference frame, adjust aperture radius (2–40 px), compute differential magnitudes (2–3× sky annulus), and export CSV.
- **Orbits & satellite tracking**: Built-in NASA/JPL SBDB snapshot plus import for TLE, OMM JSON, and small-body JSON (`.gz` supported), with guarded INDI satellite pass tracking when supported by the mount driver.
- **Mount hand controller & limits**: Hold-to-slew directional pad with per-mount N/S and E/W flip, horizon/hour-angle limit enforcement, and automatic motion release on pointer exit, focus loss, or app pause.
- **Offline license browser**: Browse all project, catalog, Siril, glibc, NDK, Android, and font notices offline under **Setup → Open source licenses**.

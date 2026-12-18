# STRATUM 版本记录

[项目首页](README.md) · [开发与验证](docs/development/README.md) · [第三方源码与许可](THIRD_PARTY.md)

## 0.32.14

- 集成本机 Siril 1.4.5 图像处理引擎（FITS、相机 RAW、天文 SER 与脚本处理），采用可离线重建的独立八张注释表、独立 ICC 色彩配置与合规图标。
- 离线星图与目标库采用 AT-HYG 3.2、NASA/JPL SBDB 轨道快照、Stellarium v24.4 中西星座连线与可复现的合成练习星场。
- 支持 INDI 设备联调、对极轴、导星调焦、赤道仪手动控制与限位保护、序列拍摄及图库校准管理。
- 提供完整的[逐库源码与许可清单](THIRD_PARTY.md)（覆盖 149 个 ARM64 运行库与 AndroidX 原生库）、自编译 GNU libc 2.44 及离线许可浏览界面。
- 验证与交付说明见[验证记录](validation/v3214/README.md)与[交付说明](docs/development/delivery.md)。

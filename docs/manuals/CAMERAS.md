# STRATUM 0.9 · 拍摄与导星

Android 10 以上，arm64-v8a，调试签名。用 0.8 原签名覆盖安装可保留本地设置，旧的富士开关开启时映射到原生 RAW。不要先卸载，卸载可能删除原片和计划。首次使用请在有人值守的环境短曝光试拍。

## 选择图像格式

1. 在同一可信局域网连接 INDI 的 7624 端口。设备页分配主相机、赤道仪等。先在相机菜单选择单独 RAW。保存独立配置方案以便切换设备。
2. 拍摄页默认自动。驱动名称包含识别的相机品牌、提供原生传输和独立 RAW 档时，优先原生。自动策略是启发式，无法事先确认每个固件的解码能力。通用 GPhoto 名称可手选原生 RAW。拍摄前按驱动能力切换格式，结束时尝试还原。相机拒绝切换时检查设备面板。ISO、增益、偏置、温度、制冷、ROI 及合并通过所公布属性进入编辑。像元修正用于记录和显示，不向盲解传入尺度。
3. 初次验证可选本机。双存要求 UPLOAD_BOTH，缺少时回退本机。主机模式没有回传预览，不能在平板浏览主机目录。极轴、自动对焦和居中需要图像回传。
4. 快览来自完整到达的内嵌 JPEG，RAF 按头定位，其他格式按前 16 MiB 内的 JPEG 标记尽力提取。缩略图可能较小。缺失或压缩传输时等完整解码。最终显示、HFR 和解算使用传感器像素。夜视下图像仅显示红色，拉伸不修改文件。彩色不能还原没有 CFA 元数据的单色图。
5. 完整接收的支持扩展名原片先入库，解码失败可从图库导出。长度异常、RAF 头损坏或传输中断会拒收。先备份到图库以外的位置再清理应用数据。未知扩展名、双文件 RAW+JPEG 和独立 JPEG 拍摄不在支持范围。

## 兼容性与证据

|类别|接收路径|本轮验证范围|
|---|---|---|
|Sony A7S|ARW|7 张真实星空，Bayer|
|Fujifilm X-T3|RAF|2 张日间原片，含无损压缩，星空缺样|
|Fujifilm X-S10|RAF|银河广角单张，其他型号未验证|
|Canon EOS R6 Mark II|CR2 / CR3|极光 CR3 单张已解码，盲解未匹配，CR2 只验证字节回放|
|Nikon Z 6|NEF / NRW|银河广角 NEF 单张，NRW 未验证|
|Panasonic、Olympus / OM、Pentax|RW2 / ORF / PEF / DNG|字节回放，原片未验证|
|Celestron Origin|RGGB FITS|5 张 M51 单张曝光，[Tom Davenport / OriginStack](https://doi.org/10.5281/zenodo.23895652)，[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)|
|Andor Aspen CG16M|单色 FIT|2 张 KELT-16 b 单张曝光|
|ZWO、QHY、Player One、SVBONY、ToupTek 等|标准 FITS、FITS.FZ|无上述品牌实机。标准 INDI Simulator 和合成 Rice 测试另列|

全部实机控制待验证。LibRaw 0.22.3 必须能解出三色 CFA 单平面原始数据。部分 CR3、压缩或线性 DNG、特殊传感器可能不支持。FITS 支持二维、三平面 RGB、BAYERPAT 的 RGGB/GRBG/GBRG/BGGR 和 XBAYROFF/YBAYROFF。FITS.FZ 使用 CFITSIO。自定义压缩和多扩展拼图未覆盖。

## 双导星

- 内置模式仅需 INDI。分配独立导星相机、脉冲接口，校准后开启导星。断网后平板不能继续修正。
- 外部模式在主机预先启动 [官方 PHD2](https://github.com/OpenPHDGuiding/phd2/wiki/EventMonitoring)，选好设备方案并开启服务器。多星设置在 PHD2 端完成。不要让两个程序同时控制导星相机。在导星页切换到 PHD2，地址留空沿用 INDI，默认 TCP 4400。选择主机支持的曝光秒数。连接会尝试连接所选方案的设备。先确认设备名再执行校准并导星。读取导星图仅按需请求星点小图。
- 手动可暂停、恢复、抖动和停止。离开外部模式前先等 Stopped，断开 PHD2 连接再切换。运行自动导星计划前结束已有导星。计划会等待稳定，翻转前停止、重居中后重新校准。抖动请求为 4 像素，稳定门限为 1.5 像素，连续三次有效采样后放行。RMS 窗口最多 100 点。
- PHD2 通信中断不向主机发送停止。正在拍摄的曝光可能继续。恢复时核对端点、方案、设备、曝光档位、校准、导星、INDI 会话和赤道仪位置（偏差小于 0.1°），再等待新采样。校准或抖动中断、缺少位置、状态变化或超时需要人工核实。遇到主机已更换，在主机确认导星已停止后才能手动解除关联。暂停计划与停止 PHD2 是两个操作。
- INDI 也掉线时原有计划暂停，核对相机文件、待确认帧、赤道仪位置和主机导星后再启动。平板失联不能翻转或停放。没有自研主机守护程序。请勿将未认证的 INDI 或 PHD2 端口暴露到公网。

## English

Connect to INDI on port 7624. Select a device profile and choose Auto, FITS or Native RAW. Use RAW only in camera. Start with Tablet storage and verify the downloaded original before switching to Both. Host storage does not supply a remote gallery. Quick JPEGs are framing aids. Analysis reads linear pixels from the original. Unsupported models may require switching back to FITS.

Use Internal for an INDI-only setup. For PHD2, start the official application on the host, select and verify the equipment profile and enable its server. Connect on port 4400, choose a supported exposure, then calibrate and guide. Stop and disconnect before changing engines. During connection loss the host may still guide. Verify exposure, pointing and guiding before resuming any uncertain job. Meridian flips and parking require a live tablet connection.

## 导星相机到底要多大？

导星相机独立分配，主相机的 2600 万或 6000 万像素不参与内置导星的取帧。以 [ASI120MM Mini](https://us.zwoastro.com/products/mini-cameras) 的 1280 × 960 输出为例，16 位未压缩 FITS 加上 INDI Base64 后，每张约 3.28 MB。0.5 秒曝光不等于 0.5 秒导星周期，采集、传输、分析、脉冲和共享带宽都会影响下一次曝光时间。

1. 实测周期偏长时先停止内置导星。在导星页核对导星设备名，支持 CCD_BINNING 的设备可确认后请求两轴 2×2。驱动可能拒绝不支持的值，请核对返回状态。1280 × 960 合并后约 640 × 480，视场基本不变，星点采样变粗。调整后请重新校准。
2. 若驱动没有合并功能，可通过 ROI 入口改导星相机 CCD_FRAME。尽量保留多颗清晰恒星以及抖动余量。不要同时修改主相机 ROI。320 × 240 是负载对照，不适合作为所有设备的默认设置。
3. 使用 PHD2 时在主机调整导星相机。导星页优先显示 PHD2 返回的帧尺寸。查看星点图会额外请求一小块数据，正常导星无需将整幅导星图送到平板。

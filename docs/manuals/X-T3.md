# 富士 X-T3 · RAF 直传与取景

## 首次使用

1. 通过 USB 将 X-T3 接到现有 INDI 主机，使用能控制该机并返回原生 RAF 的驱动。先在机身设置单独 RAW，可选无损压缩。不要选 RAW + JPEG。不同驱动版本对富士联机拍摄的支持有差异。
2. 打开「设备」，连接并指定主相机。在「拍摄」或「计划」将拍摄格式设为「原生 RAW」，启用快速预览。切换相机后核对格式。建议先选 CLIENT 试拍 1 秒，确认图库出现 .raf，再切换 BOTH。LOCAL 只存主机，无平板快览。
3. 保持取景器可见。「相机快览」来自 RAF 内嵌 JPEG，带有机内色彩处理。此时原片还在传输，请等待「RAF · X-TRANS」出现后再检查星点、调整拉伸或做解析。夜视模式下两种预览都只显示红色。
4. 在「图库」选择文件，点「导出原片」。应用只改文件名，保留相机输出内容。主机副本的命名和位置由驱动决定。

## 速度与画质

- 开始收到 INDI 图像后，平板按 RAF 文件头读取内嵌 JPEG 的偏移与长度，接收足够字节就解码。样片约需先收到 2.7–2.8 MB，对应约 3.6–3.7 MB Base64 数据。快览不需要另拍一张。若缺少有效快览、内嵌图超过 12 MiB 或驱动只能发送 .raf.z，则等整张传完。
- [INDI GPhoto 驱动](https://github.com/indilib/indi-3rdparty/blob/master/indi-gphoto/gphoto_ccd.cpp) 的原生路径会先从相机取回文件，再交给 INDI。曝光结束至显示的总时间还包括 USB 读出、机内处理和驱动等待。建议使用稳定的 USB 连接，避免主机和平板之间的无线中继，优先试机内无损压缩。快览出现不代表原片已保存。
- 原片接收完毕后，本机 LibRaw 解包。应用读取实际 6×6 X-Trans 色阵列，扣除黑电平，按 4×4 区域分别合并每个颜色的采样，应用白平衡和相机颜色矩阵。样片得到 1561×1042 的彩色预览，星点分析使用对应的线性亮度。此预览用于取景，未做全分辨率精细去马赛克或机内胶片模拟。原片不应用拉伸。天文解析与自动对焦需等完整数据。极轴辅助的 RAF 时间采用发起拍摄时间加半个曝光时长估算。
- APP 按驱动公布的 CCD_CAPTURE_FORMAT 标签选择 RAW，缺少此属性时依赖机身预选。要求 CCD_TRANSFER_FORMAT 支持 FORMAT_NATIVE。若驱动有可写的 CCD_COMPRESSION，暂时停用额外传输压缩。该设置与机内无损压缩独立。结束时尝试恢复改动，断线后需在设备面板核对。仅主相机启用，导星相机仍走 FITS。
- 收到错误格式请检查驱动能否发送扩展名为 .raf 的原片。若驱动只提供 FITS、JPEG 或无法识别 RAW 选项，请关闭此模式。服务端不需要安装 STRATUM 程序。

## English

Select the X-T3 as the main camera and choose RAW only on the camera. Choose **Native RAW** and enable quick preview under Capture or Plan. Use CLIENT or BOTH. The INDI camera driver must support Native transfer. The first view uses the camera JPEG embedded in the incoming file. Wait for **RAF · X-TRANS** before stretching, solving or exporting from Files. Camera readout precedes INDI transfer and varies with hardware. Night mode is red only. No custom host service is needed.

## 0.8 · 同时导星和盲解

主相机和导星相机共用无线带宽。导星曝光时间只是一个周期中的一部分，实际还要加上传图、星点测量和脉冲纠偏时间。如果导星间隔明显变长，优先减小导星相机的输出画幅，确保导星星场仍有充足的可用星点。

0.8 为导星循环单独安排工作线程，使用 INDI 属性回执唤醒等待中的导星指令。盲解放在较低优先级的独立线程上，导星期间相邻两次后台校验至少间隔 200 毫秒。首次校验和手动盲解不增加这段等待。取景器显示相机快览期间暂停处理被遮住的旧画面。测试结果详见 [并发测试记录](../development/TESTS.md)。

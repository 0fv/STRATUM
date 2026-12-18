# Siril 离线注释表

2026-12-18 · STRATUM · 八张新编注释表按 [CC BY-SA 4.0](../../CC-BY-SA-4.0.txt) 共享。署名、输入许可和改动说明见 [Siril-annotations.txt](../../app/src/main/assets/notices/Siril-annotations.txt)。原 Siril 代码保留原许可。旧表的权利状况没有改变。

[输入归档](sources.zip)按上游文件逐一保存，[清单](SHA256SUMS)记录未压缩文件摘要。脚本还使用工程的 western.bin 和 modern.fab。原始数据来源如下。

| 文件 | 来源和处理 |
| --- | --- |
| messier、ngc、ic | [Mattia Verga 的 OpenNGC](https://github.com/mattiaverga/OpenNGC/tree/d839b002484f4de9b3c3ead060df2bf12bc1e072) 的 NGC.csv 和 addendum.csv。转为角度，取长轴和 V 星等，缺 V 时回退到 B。排除无坐标的 NonEx。NED01 等分量生成 _1 等后缀。为兼容常用脚本保留 M102 指向 NGC5866 的约定。 |
| stars | [David Nash 的 HYG 4.1](https://github.com/astronexus/HYG-Database/tree/main/hyg/CURRENT) 的 hygdata_v41.csv。保留有专名、拜耳编号、弗兰斯蒂德编号或变星名的恒星，赤经从小时转度，自行单位为毫角秒每年。 |
| constellations、constellationsnames | [Stellarium Modern v24.4](https://github.com/Stellarium/stellarium/tree/v24.4/skycultures/modern) 的 constellation_names.eng.fab 和[现有连线](../constellations/modern.fab)。沿用 [AT-HYG 3.2 制图坐标](../../sky_layers.py)。球面平均得到名称锚点，处理跨零时的线段。 |
| ldn、sh2 | [Cosmic Explorer](https://github.com/Cosmic-Nexus-Apps/Cosmic_Explorer/tree/44a212d3951b994abf9a018405f97825171d5106) 的 catalog/nebulae.csv 及原署名。选择整数编号，用 NGC 1977 对应项消除 Sh2-279 重号。原材料中的混合历元和个别错配按下述步骤处理。 |

## 星云位置复核

参考 [Lynds 暗星云](https://heasarc.gsfc.nasa.gov/W3Browse/nebula-catalog/ldn.html) 和 [Sharpless H II 区](https://heasarc.gsfc.nasa.gov/W3Browse/all/hiiregion.html) 的编号和 J2000 中心，见 [HEASARC 数据使用说明](https://heasarc.gsfc.nasa.gov/docs/heasarc/data_policy.html)。只记录换算决策及个别天体的中心事实值，未打包两份参考数据库，也不声称获得它们的独占权或转授权。

对 LDN 和 Sh2 分别按 1950 和 1900 分点进行 IAU 1976 岁差近似，检查与参考点的大圆距离。差值超过 0.03° 时重新检查，原值若已符合范围则保留。缺项或两种解释都不符合时使用四舍五入至 0.001° 的参考中心，并丢弃冲突别名。[例外表](epochs.json)记录保留的 23 个原值与 69 个补正或补缺中心。这个阈值是相对参考表的验收条件，不能解释为实际天体的测量精度。不同目录会为扩展天体选取不同中心。

常规构建无需联网获取星表。项目根目录运行以下命令，默认只读。第一条从开放输入重新计算八张表，同时检查两处打包结果。第二条是可选的独立复核，在工程外准备 NASA 的 [ldn.tdat.gz](https://heasarc.gsfc.nasa.gov/FTP/heasarc/dbase/tdat_files/heasarc_ldn.tdat.gz) 和 [hiiregion.tdat.gz](https://heasarc.gsfc.nasa.gov/FTP/heasarc/dbase/tdat_files/heasarc_hiiregion.tdat.gz) 后运行。脚本检验固定摘要并重新推导全部例外。

```sh
python3 tools/siril_tables.py
python3 tools/siril_tables.py --reference /path/to/reference
```

重新封装时运行 `python3 tools/siril_tables.py --write` 和 `python3 tools/static_notices.py --write`，核对修改并更新声明摘要。脚本不会下载旧表。原文件名只用于 Siril 的读取接口，旧内容的摘要用于阻止误打包。

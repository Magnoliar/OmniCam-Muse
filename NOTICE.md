# 作者、致谢与第三方来源

OmniCam Muse 以 GPL-3.0 发布（[LICENSE](LICENSE)）。

## X10 Pro Max 移植与增强分支

- 维护作者：Magnoliar
- 新增工作：OPPO Find X10 Pro Max（PMX110）全开关架构适配与 KSU 挂载、POP 鱼眼环形遮罩与 HAL 路由修复、理光 GR v3 HLG 滤镜重构与 V2 硬件缓冲拍照打通、美食模式 HAL 修复，以及自研线性光光学移轴虚化与高光光斑引擎。

## 上游原版项目

- 来源：https://github.com/benbaobaoshigemi/OmniCam-Muse
- 许可：GPL-3.0
- 衷心感谢 benbaobaoshigemi 创作并开源 OmniCam Muse（Find X9 Ultra 原版实现），本分支全部基础框架、大师色彩内核、滤镜系统、水印引擎与反向工程成果均源于上游源码贡献。

## PhotonCamera（bjzhou 分支）

- 来源：https://github.com/bjzhou/PhotonCamera
- 许可：Apache License 2.0，全文见 [LICENSES/Apache-2.0-PhotonCamera.txt](LICENSES/Apache-2.0-PhotonCamera.txt)
- 涉及：`app/src/main/cpp/master_canon.*`（Canon 照片风格引擎）、`app/src/main/cpp/master_dt.*`（AgX、darktable sigmoid / filmic 影调引擎）、`tools/mastercolor/engines_canon.py`、`tools/mastercolor/engines_dt.py`，以及由这些引擎生成的 `module/payload/master_color/looks/` 里的 `canon_*`、`agx`、`filmic`、`sigmoid` 表。

## Spektrafilm

- 来源：https://github.com/andreavolpato/spektrafilm（作者 Andrea Volpato），经 PhotonCamera 的 `cpp/spektrafilm` 实现调用
- 代码许可：GPL-3.0。涉及 `tools/mastercolor/spektrafilm_driver.cpp`、`tools/mastercolor/looks.py` 的胶片部分。
- 胶片配置文件与导出的 LUT 许可：CC BY-SA 4.0，全文见 [LICENSES/SPEKTRAFILM_LICENSE.txt](LICENSES/SPEKTRAFILM_LICENSE.txt)。涉及 `module/payload/master_color/looks/film_*.bin` 与 `module/payload/master_color/looks/tables/`。

## Lumix 照片风格

`module/payload/master_color/looks/` 里的 Lumix 表由 Panasonic Lumix S9 的照片风格数据整理而来。

## OPPO 相机数据与计算内核

- `module/payload/master_color/looks/x8u/LMTLut0..3` 来自 Find X8 Ultra（PKJ110 17.0.0.104）的原厂大师 LMT。
- `app/src/main/cpp/ccm_dump_source.h` 的采样、白平衡与 CCM 计算前缀整理自 PMA110 原厂 `libOPAlgoCamHybridRaw.so` 的 ProProc OpenCL 内核，用于同帧线性 RGB 转储。

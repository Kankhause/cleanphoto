# CleanPhoto / 去元数据

[![build-apk](https://github.com/Kankhause/cleanphoto/actions/workflows/build.yml/badge.svg)](https://github.com/Kankhause/cleanphoto/actions/workflows/build.yml)

> 一个本地运行的 Android 小工具：去掉照片里的位置、拍摄时间、机型、厂商参数等元数据，**不重编码、像素不变**，
> 生成的图片通过系统 MediaStore 写回相册，相册里直接可见。
> A tiny offline Android tool that strips EXIF/XMP/vendor metadata from photos **without re-encoding pixels**, and writes the result back through MediaStore so the gallery sees it.

---

## 中文

### 功能

- **JPG / PNG / WebP 无损去元数据**：只删元数据字节，像素数据原样保留（不重编码、画质不变）
  - JPEG：EXIF、XMP、IPTC、APP3–APP15 厂商私有段、MPF、注释、缩略图；EOI 后追加的数据（如小米动态照片的视频块）也一并丢弃
  - PNG：`tEXt` / `zTXt` / `iTXt` / `eXIf` / `tIME`
  - WebP：`EXIF` / `XMP ` 块（RIFF 结构严格校验，坏文件拒绝处理）
  - ICC 色彩配置保留（不偏色），但把里面的 `cprt` / `desc` 版权与描述文本抹掉
- **HEIC / AVIF → JPG**：系统解码后转成 JPG（质量 92，**有损**），原文件不动；先读方向再烘进像素，避免转出来横着
- **两种模式**
  - 副本模式（默认）：生成 `photo-clean-01.jpg` 之类的干净副本，放在原图所在的相册
  - 覆盖模式：直接改写原图文件本身，路径 / 相册 / 文件名都不变（Android 11+）
    - 写前备份到 App 私有目录，写完逐字节校验
    - 失败自动回滚；进程被杀下次启动会恢复或另存（`.writing` / `.done` 状态机）
- **不发网络请求、无广告、不收集任何数据**，所有处理都在手机上完成
- 支持从相册「分享」进来，批量处理多张

### 格式支持

| 格式 | 副本模式 | 覆盖模式 |
|---|---|---|
| JPEG | 无损 ✅ | 无损 ✅（Android 11+） |
| PNG | 无损 ✅ | 无损 ✅ |
| WebP | 无损 ✅ | 无损 ✅ |
| HEIC/HEIF | 转成 JPG（有损）⚠️ | 不支持（提示用副本） |
| AVIF | 转成 JPG（有损）⚠️ | 不支持 |
| 视频 / RAW | 不支持 | 不支持 |

### 安装

- 到 **Releases** 下载最新的 `cleanphoto-*.apk`，允许「未知来源」后安装
- 最低 Android 10（API 29）；覆盖模式需要 Android 11（API 30）+

### 使用

1. 相册里打开照片 → 分享 → 选「去元数据」（推荐，可多选）
2. 或打开 App →「选择照片」/「处理最近一张照片」
3. 需要直接替换原图时，勾选「直接覆盖原图」，确认系统弹出的授权

### 权限

| 权限 | 用途 |
|---|---|
| `READ_MEDIA_IMAGES` / `READ_EXTERNAL_STORAGE`（≤ Android 12） | 查原图在哪个相册目录、处理「最近一张」 |
| `READ_MEDIA_VISUAL_USER_SELECTED`（Android 14+） | 兼容「仅选中的照片」部分授权 |

覆盖模式还会用到系统的「修改这些照片」授权（`MediaStore.createWriteRequest`），一次性、由用户确认。

**没有网络权限**，不会上传任何照片或信息。

### 构建

依赖：

- JDK 17
- Android SDK：`platforms;android-34` 的 `android.jar`、`build-tools;34.0.0` 的 `d8.jar`
- `aapt2` / `zipalign` / `apksigner`（Google build-tools 或发行版包）

```bash
export ANDROID_HOME=$HOME/Android/Sdk
./build.sh          # 产出 build/cleanphoto-*.apk
```

**Linux ARM（含 Termux proot / Ubuntu arm64）**：Google 的 build-tools 二进制是 x86_64，
请安装发行版的 build-tools（`apt-get install android-sdk-build-tools`），脚本会自动优先使用
`/usr/lib/android-sdk/build-tools/29.0.3`；`d8.jar` 仍取 Google 的 `build-tools/34.0.0`。

**签名**：仓库里**不含**签名密钥。默认使用 `$HOME/.config/cleanphoto/keystore.jks`，密码存在
`$HOME/.config/cleanphoto/pass.txt`；没有就自动生成一个随机密钥。也可以用环境变量覆盖：

```bash
CLEANPHOTO_KEYSTORE=/path/to/my.jks CLEANPHOTO_STORE_PASS=*** ./build.sh
```

CI 每次构建都会生成新的临时密钥，所以 **CI 产物不能覆盖安装到已安装的版本上**；
要发布可升级的版本，请用固定的 keystore 自己构建，或把签名材料放在 CI secrets 里。

### 测试

```bash
./tools/run-tests.sh 任意几张图片.jpg   # 纯 JVM 测试去元数据逻辑，输出 *.clean.*
```

CI 会构建 APK 并上传 artifact。

### 已知限制

- **小米相册的详情缓存**：覆盖原图后，相册详情里的「拍摄参数」可能仍然显示旧值（相册自己按条目缓存，
  文件其实已经干净）。需要相册重建索引才会刷新；想要详情干净请用副本模式。
- **原图在 `Download/` 等目录时**：Android 只允许 App 把图片写进 `DCIM/` 或 `Pictures/`，
  这类原图的副本会自动落到 `DCIM/Camera/`（结果里会提示）。
- **HEIC/AVIF**：方向与超大图内存只做了代码级验证，没有覆盖所有机型，建议先拿一张试。
- **覆盖模式是破坏性操作**：虽然有备份/回滚/崩溃恢复，仍建议先备份重要照片。
- 界面目前只有中文（App 名称在英文系统下显示 CleanPhoto）。

### 项目结构

```
AndroidManifest.xml          # 单 Activity，含分享入口
src/io/github/ccch1mneyyy/cleanphoto/
  MainActivity.java          # 界面 + 权限 + 副本/覆盖流程
  MetaStripper.java          # 纯 Java：JPEG/PNG/WebP 去元数据
  HeicToJpeg.java            # HEIC/AVIF 转 JPG（含方向）
  MediaStoreSink.java        # MediaStore 查询与写入
  OverwriteBackup.java       # 覆盖前备份与崩溃恢复
  MinimalExif.java / OrientationProbe.java
tools/                       # JVM 测试入口
build.sh                     # 无 Gradle 构建脚本
```

### 免责声明

本工具会改写 / 删除照片中的元数据，覆盖模式下原文件内容不可恢复。使用前请自行备份，
作者不对任何数据丢失负责。

### License

**MIT + NO CLAUDE License（MITNC-1.0）**，见 [LICENSE](LICENSE)。

对任何个人或实体按 MIT 式条款授权，唯独把 **Anthropic, PBC** 及其关联方（人员、爬虫、训练/评估管线、产品与内部研究模型）排除在外，并保留文本与数据挖掘权利。
这是自定义的源码可用许可，**不是 OSI 认可的开源协议**（GitHub 会把 License 显示为 Other）。

> 注：本仓库 v2.3 及更早的提交/Release 曾以 GPL-3.0 发布，那些已发布的版本仍按 GPL-3.0 有效；本次变更为后续版本生效。

---

## English

**CleanPhoto** is a small, offline Android utility that strips metadata (EXIF/XMP/IPTC/vendor blocks)
from photos **without re-encoding the pixels**, then writes the result through MediaStore so it shows up
in the system gallery.

### Features

- Lossless metadata stripping for **JPEG, PNG, WebP** (pixel data untouched)
- **HEIC / AVIF → JPEG** conversion (quality 92, lossy) in copy mode; orientation is applied to pixels
- Two modes:
  - **Copy** (default): writes `photo-clean-01.jpg` next to the original album
  - **Overwrite** (Android 11+): rewrites the original file in place, same path/name/album,
    with backup, byte-level verification, rollback and crash recovery
- No network permission, no ads, no telemetry. Everything runs on-device.
- Accepts images via the system share sheet

### Install

Download the latest `cleanphoto-*.apk` from **Releases**, allow "install unknown apps", install.
Requires Android 10+ (API 29); overwrite mode requires Android 11+.

### Build

Requires JDK 17, Android SDK `platforms;android-34`, `build-tools;34.0.0` (for `d8.jar`),
and `aapt2` / `zipalign` / `apksigner`.

```bash
export ANDROID_HOME=$HOME/Android/Sdk
./build.sh
```

On Linux ARM hosts use the distro build-tools (Google ships x86_64 binaries only); the script
prefers `/usr/lib/android-sdk/build-tools/29.0.3` when available.

The repository does **not** contain a signing key. By default the script uses
`$HOME/.config/cleanphoto/keystore.jks` and generates one if missing. Override with
`CLEANPHOTO_KEYSTORE` / `CLEANPHOTO_STORE_PASS`.

### Known limitations

- Xiaomi/MIUI gallery caches per-item EXIF for the details page: after an in-place overwrite the
  details page may still show old values even though the file is clean. Use copy mode if you need
  a clean details page.
- Images cannot be inserted into `Download/` by apps (Android restriction); copies of such originals
  fall back to `DCIM/Camera/`.
- HEIC/AVIF orientation and large-image handling are not verified on every device.
- Overwrite mode is destructive. Back up important photos first.

### License

**MIT + NO CLAUDE License (MITNC-1.0)**, see [LICENSE](LICENSE).

MIT-style permissions for everyone **except Anthropic, PBC** and its affiliates (personnel, crawlers, training/evaluation pipelines, products, internal research models), with text-and-data-mining rights reserved. This is a custom source-available license, **not OSI-approved open source** (GitHub shows it as "Other").

> Note: older commits/releases (v2.3 and earlier) were published under GPL-3.0 and remain GPL-3.0 for those copies; the change applies to later versions.

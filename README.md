<div align="center">

# HyperMusicCover (`my-custom`)

<img src="./screenshot/logo.png" width="120px" />

### 基于官方 HyperMusicCover 维护的 HyperOS 4 定制分支

[![Android](https://img.shields.io/badge/Android-17%20%7C%20HyperOS%204-3DDC84?logo=android&logoColor=white)](https://www.android.com/)
[![Version](https://img.shields.io/badge/Version-v0.9.62__watney103-blue)](https://github.com/watney318/HyperMusicCover/tree/my-custom)
[![License](https://img.shields.io/badge/License-AGPL--3.0-orange)](./LICENSE)

</div>

---

## 说明

本分支为基于官方原版项目 **[zyl6932/HyperMusicCover](https://github.com/zyl6932/HyperMusicCover)** 维护的个人定制分支（当前同步官方上游基准版本 **`v0.9.62`** / `7086a6e`），版本号为 `0.9.62_watney103`（`versionCode = 962103`）。

- 仅支持 **HyperOS 4**（HyperOS 3 及其他 ROM 未适配）。
- 模块核心功能说明、效果预览与第三方致谢请查阅[官方原版仓库](https://github.com/zyl6932/HyperMusicCover)。

## 定制改动与修复

相比官方原版，本分支主要新增与修复以下内容：

### `v0.9.62_watney103` 新增与优化

1. **平板/宽屏适配与旋转无缝过渡**
   - 宽屏封面按高度居中排布，配合镜像侧边模糊与水平边缘羽化，并升级 `WallpaperVideo` GL 着色器支持双轴镜像采样与旋转平滑插值。
   - 预合成另一方向封面布局并在纹理上传时采用实时屏幕方向，消除横竖屏切换后的尺寸跳变。
2. **高清静态/动态封面增强与严格专辑版本匹配**
   - 新增「高清封面增强」开关与 `HdArt`/`HdCover` 高清封面缓存管线（最高 3000px）；动态封面分辨率上限提升至 2160p，支持 HEVC/H.264 码率优选与兼容动态视频播放（`CompatVideo`），并通过 `AlbumMatch` 避免跨版本专辑误匹配。
3. **锁屏歌词独立取色与亮色封面自适应**
   - 锁屏歌词主色提取与顶部时钟采样解耦，结合 Rec. 709 平均亮度在亮色封面上动态抬升 HCT 亮度，提升歌词可读性。
4. **新增 HyperPoster 超级壁纸兼容模式**
   - 新增 `HyperPosterCompat` 状态自动检测与兼容开关，适配 HyperPoster 超级壁纸场景下的封面与背景协同。
5. **内置锁屏通知中心（LockShade）与材质体验升级**
   - 新增「通知平铺展开（`LockShadeNoSink`）」「右上角下拉控制中心（锁屏同款）」与「手机横屏启用一体化通知中心」开关，清理旧外部互斥开关与横屏分栏遗留代码，并强化 HyperLight SFG 桥接、背景渲染与单元测试覆盖。

### `v0.9.62-watney102` 新增与优化

1. **新增内置锁屏通知中心（LockShade，锁屏通知一体化）**
   - 解锁状态下下拉状态栏（控制中心区域除外）进入锁屏风格通知中心，无缝复用锁屏音乐封面、时钟、媒体卡、歌词、沉浸场景（如倒计时等全屏帧同步跟随）与锁屏超级岛状态。
   - 新增独立「锁屏通知中心」设置页，提供两套可选样式：
     - **柔光玻璃样式**：支持圆角液态/柔光玻璃帘幕、背景模糊缩放与倍率、底层/帘幕模糊半径及柔光玻璃折射强度调节。
     - **高斯模糊样式**：无屏幕 R 角高斯模糊遮罩，壁纸固定位置随遮罩展开且遮罩外桌面不淡出，支持遮罩内桌面模糊半径、壁纸过渡模糊半径与桌面完全隐去进度调节。
   - 支持自定义背景图片来源（跟随系统锁屏壁纸 / 自定义图片，支持区分横竖屏壁纸）、竖屏「通知不沉底」及一键恢复默认设置。
2. **新增「材质」设置页并接入 HyperLight SFG API**
   - 提供「原有兼容方案」与「接入 HyperLight SFG API」二选一模式，切换实时生效。
   - 接入 HyperLight 1.2.5+ 官方只读 SFG API，实时同步 42 槽柔光玻璃参数、模糊半径与混色，并启用 `0x484C5347` 防冲突隔离；当 API 不可用或柔光玻璃未开启时自动回退系统原生材质。
   - 设置页实时检测并展示 HyperLight SFG API 连接状态、版本号与修订号，支持点击手动刷新。
3. **锁屏超级岛分层策略（Tier 1 / Tier 2）与交互优化**
   - 引入 `IslandTierPolicy` 分层展开规则：Tier 1（音乐及带沉浸页面的焦点通知，如倒计时、高德导航/公交）同时仅展开一张并互相替换；Tier 2（普通焦点通知，如验证码、日程等）支持多卡共存、不顶替 Tier 1 且始终位于 Tier 1 下方。
   - 优化锁屏超级岛点击收起（`collapseRowByTap`）、通知栈测量与避让布局、锁屏点击放行与解锁滑动区域（`UnlockSwipeRegion` / `LockTaps`）以及热重载策略。
4. **单元测试与 Hook 校验完善**
   - 新增 LockShade 核心/布局/触摸/UI Provider、`IslandTierPolicy` 与 `material` 模块单元测试，并补充 `hook-ids.txt` 校验项。

### 既有定制改动（自 `v0.9.62-watney` 起）

1. **修复锁屏超级岛玻璃材质偏暗问题并适配 HyperLight 材质修改**
   - 直接对齐 SystemUI 原生通知条材质与 SDFT 容器模糊，移除无普通通知时回退媒体卡 `#99000000` 暗黑叠层及模糊半径二次缩放。
   - 保留 `IslandNotificationBackgroundView` 类名特征与 R8 规则，使 HyperLight 的柔光玻璃、通知染色、玻璃统一与混合色修改可直接作用于锁屏超级岛与快捷按钮背景（不含 NSSL 专属的实验性液态玻璃 Beta 管线）。
   - 新增「使用通知中心亮色玻璃」可选开关，可在未开启玻璃统一时强制采用下拉通知中心的亮色玻璃参数。
2. **修复息屏 / 锁屏切换时快捷按钮闪烁与异常问题**
   - 修复息屏与锁屏状态切换、全屏 AOD 淡出及快捷视图重建过程中快捷按钮背景的闪烁、错位与状态残留。
3. **锁屏超级岛与左右快捷按钮背景双向解耦**
   - 将「启用锁屏超级岛」与「启用锁屏快捷按钮背景」拆分为完全独立的平级开关，支持只开超级岛、只开快捷按钮背景或两者同时开启；关闭任意一项时完整清理形变矩阵并恢复系统原生图标着色。
4. **新增壁纸切换模糊过渡效果**
   - 在原壁纸与音乐封面切换及切歌时叠加柔和模糊过渡效果，并同步作用于锁屏与解锁通知中心背景。

## 许可证与免责声明

- 本项目自有代码遵循 **GNU Affero General Public License v3.0（AGPL-3.0）** 开源，详见 [LICENSE](./LICENSE) 与 [NOTICE](./NOTICE)；致谢与上游版权归 [zyl6932/HyperMusicCover](https://github.com/zyl6932/HyperMusicCover) 及相关开源项目所有。
- 本模块会修改系统界面进程（`SystemUI`）及壁纸进程行为，仅供学习、研究与个人使用，使用风险由使用者自行承担。

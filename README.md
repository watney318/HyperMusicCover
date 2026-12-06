<div align="center">

# HyperMusicCover (`my-custom`)

<img src="./screenshot/logo.png" width="120px" />

### 基于官方 HyperMusicCover 维护的 HyperOS 4 定制分支

[![Android](https://img.shields.io/badge/Android-17%20%7C%20HyperOS%204-3DDC84?logo=android&logoColor=white)](https://www.android.com/)
[![Version](https://img.shields.io/badge/Version-v0.9.62--watney-blue)](https://github.com/watney318/HyperMusicCover/tree/my-custom)
[![License](https://img.shields.io/badge/License-AGPL--3.0-orange)](./LICENSE)

</div>

---

## 说明

本分支为基于官方原版项目 **[zyl6932/HyperMusicCover](https://github.com/zyl6932/HyperMusicCover)** 维护的个人定制分支（当前同步官方上游基准版本 **`v0.9.62`** / `7086a6e`），版本号为 `0.9.62-watney`（`versionCode = 962001`）。

- 仅支持 **HyperOS 4**（HyperOS 3 及其他 ROM 未适配）。
- 模块核心功能说明、效果预览与第三方致谢请查阅[官方原版仓库](https://github.com/zyl6932/HyperMusicCover)。

## 定制改动与修复

相比官方原版，本分支主要新增与修复以下内容：

1. **兼容 HyperLight 一体化控制中心（通知锁屏一体）**
   - 解锁下拉通知中心时同步音乐封面、时钟、媒体卡、歌词与锁屏超级岛状态。
   - 适配 HyperLight 展开/收起过渡期的锁屏触摸放行与底部手势避让，以及通知栈底线与兼容视图状态同步。
2. **修复锁屏超级岛玻璃材质偏暗问题并适配 HyperLight 材质修改**
   - 直接对齐 SystemUI 原生通知条材质与 SDFT 容器模糊，移除无普通通知时回退媒体卡 `#99000000` 暗黑叠层及模糊半径二次缩放。
   - 保留 `IslandNotificationBackgroundView` 类名特征与 R8 规则，使 HyperLight 的柔光玻璃、通知染色、玻璃统一与混合色修改可直接作用于锁屏超级岛与快捷按钮背景（不含 NSSL 专属的实验性液态玻璃 Beta 管线）。
   - 新增「使用通知中心亮色玻璃」可选开关，可在未开启玻璃统一时强制采用下拉通知中心的亮色玻璃参数。
3. **修复息屏 / 锁屏切换时快捷按钮闪烁与异常问题**
   - 修复息屏与锁屏状态切换、全屏 AOD 淡出及快捷视图重建过程中快捷按钮背景的闪烁、错位与状态残留。
4. **锁屏超级岛与左右快捷按钮背景双向解耦**
   - 将「启用锁屏超级岛」与「启用锁屏快捷按钮背景」拆分为完全独立的平级开关，支持只开超级岛、只开快捷按钮背景或两者同时开启；关闭任意一项时完整清理形变矩阵并恢复系统原生图标着色。
5. **新增壁纸切换模糊过渡效果**
   - 在原壁纸与音乐封面切换及切歌时叠加柔和模糊过渡效果，并同步作用于锁屏与解锁通知中心背景。

## 许可证与免责声明

- 本项目自有代码遵循 **GNU Affero General Public License v3.0（AGPL-3.0）** 开源，详见 [LICENSE](./LICENSE) 与 [NOTICE](./NOTICE)；致谢与上游版权归 [zyl6932/HyperMusicCover](https://github.com/zyl6932/HyperMusicCover) 及相关开源项目所有。
- 本模块会修改系统界面进程（`SystemUI`）及壁纸进程行为，仅供学习、研究与个人使用，使用风险由使用者自行承担。

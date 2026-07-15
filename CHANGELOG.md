# Changelog

All notable changes to Nyanpasu Wallpaper will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## [Unreleased]

## [1.2.5] - 2026-07-15

### Changed
- 6 / 12 / 24 小时调度改为轻量周期 ticker 投递独立的一次性换图任务；搜索、下载或网络重试不再改变周期时钟。
- 应用回到前台时会检查周期 ticker，健康任务使用 `UPDATE` 保留原计时锚点，丢失或终止的任务会自动重建。

### Fixed
- 修复周期任务一次离线、API 无结果或写入冲突后进入 WorkManager 指数退避，导致第一次 6 小时能更新、后续长期不再按期更新的问题。
- 修复 prepared A/B 槽应用失败后反复重放同一张坏图并跳过联网兜底；坏槽现在会清除文件、URL 与 fingerprint，再尝试备用槽。
- 修复退避中的自动/手动任务被当作正在执行而永久阻塞后续周期，以及切换到周期模式后旧 Daily 闹钟仍额外触发一次的问题。

## [1.2.4] - 2026-07-12

### Changed
- Required Tag 继续保持硬约束；Preferred Tag 仍可有限回退，但所有来源必须先通过 URL 白名单与 recent 去重才有资格赢得竞速。
- 图片下载关闭跨域自动跳转，改为逐跳校验 HTTPS 与域名白名单；下载 Bitmap 不再保留额外内存副本。
- 发布流程固定第三方 Actions、校验 Gradle Wrapper、限制 tag 必须位于 `main`，并在上传前验证 APK 版本和官方签名证书。

### Fixed
- 修复快速但无效/重复的 API 结果取消较慢有效来源，以及独立锁屏先普通搜索再去重导致 30 秒预算几乎耗尽的问题。
- 修复 TBIB 缺少 `file_url` 时始终无结果、失效 Lolicon 镜像造成额外等待、Xbooru 域名错误及 Pure 模式分级过滤过宽。
- 修复任务执行中修改 Tag、R18、Style 或 Home/Lock 后，旧 urgent/complement 仍可能应用旧配置；双图部分失败不再把旧 Lock 文件误当作新配对。
- 修复撤销精确闹钟权限后 Daily fallback 不恢复、周期任务因联网约束无法离线消费 prepared 壁纸，以及时区/系统时间变化后 Daily 7:00 不重排。
- 修复 Android 7–9 保存相册失败、Android 10+ MediaStore 失败残留空记录，以及启动时提前请求旧版存储权限。
- 修复 Refresh/设置区在小屏、横屏或大字体下不可操作的问题，并补齐按钮按压反馈、状态说明和主要控件无障碍语义。
- 请求失败日志不再包含完整 URL、Tag 或 query；图片重定向不会把授权头带到其他 host。

## [1.2.3] - 2026-07-11

### Added
- 新增 A/B prepared wallpaper 队列：手动与自动更新优先离线消费已下载图片，单 Home、Home/Lock 联动和 lock-only 模式均可使用。
- 新增统一图片质量评分，按分辨率、裁切保留率、资源档位、文件体积与动图格式筛选多 API 结果。
- 新增当前网络会话内的 endpoint 健康度、延迟 EWMA、短时熔断与 metered 网络资源降档。
- Refresh 增加 Searching、Downloading、Processing、Applying、Saving 阶段进度。

### Changed
- Required Tag 始终是硬约束；无结果时保留当前壁纸并明确返回 no-match，不再静默换成无关图片。
- Preferred Tag 先搜索完整组合和单 Tag，再有界回退到无标签结果；Tag 改为有序 JSON 存储并限制数量/长度。
- 多图模式并行下载主图与搜索锁屏图；API 使用 550ms hedge，primary 快速 miss 时立即启动 fallback。
- VPN 不再被当作国家判断依据；官方源和镜像按当前网络中的真实成功率与延迟动态排序。

### Fixed
- Refresh 按钮不再被排队中的自动任务静默禁用；手动请求会暂停预取/自动任务并立即给出按压反馈。
- 壁纸写入移出主线程，图片下载与搜索增加总时限并移除重复探测/双重重试。
- 6/12/24 小时任务冷启动不再重置计时，普通失败也不再把 PeriodicWork 永久置为 `FAILED`。
- 修复 Daily 回退延迟误传绝对时间、自续链取消当前 Worker、升级后不恢复调度及精确闹钟异常问题。
- 自动更新关闭时会取消已排队的自动 apply，不影响用户正在执行的手动 Refresh。
- 修复 lock-only 返回成功却未写入 `FLAG_LOCK`，以及预取 lock 文件被误判为已经应用的问题。
- 修复 Danbooru `order:random` 当前稳定返回 500，以及 Gelbooru 多 Tag 被拼成单个下划线 Tag 的问题。
- 预取文件与 fingerprint 改为同一 consumer 提交，提交前后重新校验设置；fingerprint 使用保序结构的 SHA-256。
- 补齐主要控件无障碍描述、触控尺寸与按压态，修正浅色界面对比度和夜间主题混用。

---

## [1.0.0] - 2026-06-15

### 🐛 Fixed
- **粉蓝双图锁屏 loading 卡住**：锁屏已换但 App 内仍转圈；补全 UI reconcile 与 complement 入队防抖
- **自动换壁纸不生效**：周期 Worker 自 defer 无限 retry、Daily 7:00 链、onResume 误重置计时
- **CI lintDebug 失败**：通知权限 `MissingPermission` Lint 报错

### 🎉 First Public Release

#### Core Features
- **Dual-Stream Engine**：粉 = 主屏锁屏联动，蓝 = 异色双图；`WallpaperTargetMode` 为唯一语义来源
- **WYSIWYG 预览**：PhotoView 缩放/平移/裁剪，所见即所得应用到系统壁纸
- **Smart Tags**：Strict 🔒 / Soft 🎲；看板娘对 Genshin、BA、Azur Lane 等 tag 有专属台词
- **Auto-Refresh**：每日 7:00 或每 6 / 12 / 24 小时；WorkManager + 精确闹钟
- **Interactive Mascot**：200+ 台词；连点 Logo 10 次有彩蛋 🎉
- **Tools**：Undo（5 张历史）、保存到相册、7 天自动清理

#### Architecture & Quality
- UI / Work / Schedule / Search / Wallpaper 模块化分包
- **WallpaperPipeline** + **docs/WALLPAPER_STATE.md**：双图搜索 / apply 不变量
- **OEM 兼容**：小米、华为、OPPO、vivo 等机型 sync 写入策略
- **NetworkEnvironment**：VPN / 弱网自适应；`i.pixiv.re` 优先 + 镜像回退
- WorkManager 三队列（手动 / 闹钟 / 周期）；背景预取 buffer
- 单元测试覆盖 Network、UrlPolicy、OEM、双图状态机等

#### Stability Highlights
- Refresh 永远联网搜新图；Tier 去重避免连续同图
- 异色双图：主屏 partial apply 仍持久化；complement 读 live prefs
- 冷启动 reconcile urgent/complement work；onResume sync 再补双图
- 预览 Home/Lock 单击切换；apply 进行中禁用 Refresh
- Windows：`scripts/build.ps1` 独立 `.out/app-<时间戳>` 构建

#### Privacy
- ❌ No data collection · ❌ No analytics · ❌ No ads
- ✅ All images stored locally · ✅ Open source

---

### Planned
- [ ] Help/Tutorial page for first-time users
- [ ] Share wallpaper feature
- [ ] Local image import
- [ ] Wallpaper favorites/collections system
- [ ] Multiple mascot personalities (switchable)
- [ ] Custom schedule times (user-defined)
- [ ] Material You dynamic color support
- [ ] Filter and adjustment tools (brightness, contrast, blur)

---

## Version History

| Version | Release Date | Key Features |
|---------|-------------|--------------|
| 1.2.5   | 2026-07-15  | 周期 ticker、失败槽淘汰、自动调度自愈与竞态修复 |
| 1.2.4   | 2026-07-12  | 搜索竞速、TBIB、任务快照、相册权限、调度与发布安全修复 |
| 1.2.3   | 2026-07-11  | Prepared queue、Tag 语义、动态路由、周期任务与 Lock-only 修复 |
| 1.2.2   | 2026-06-13  | 网络兜底与独立锁屏去重 |
| 1.2.1   | 2026-06-13  | 启动稳定性与周期任务修复 |
| 1.0.1   | 2026-06-15  | 自动换壁纸调度修复（历史标签） |
| 1.0.0   | 2026-06-15  | 首次公开发布 + 双图 loading / 自动更新 / CI 修复 |

---

## Notes

- All releases are signed with the same keystore for update continuity
- Versions follow Semantic Versioning (MAJOR.MINOR.PATCH)
- GitHub Release ships signed `app-release.apk` (tag `v*.*.*`)

---

**Nyanpasu~ (〃＾▽＾〃) 📝**

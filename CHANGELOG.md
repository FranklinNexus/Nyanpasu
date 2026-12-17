# Changelog

All notable changes to Nyanpasu Wallpaper will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

---

## [Unreleased]

## [1.2.22] - 2026-12-17

- Tapping the preview during Refresh keeps the new thumbnail in place. Home and Lock previews can be switched again after the refresh settles.

## [1.2.21] - 2026-12-15

- Refresh shows a matching, unseen prepared wallpaper in Quick preview while the app checks for a higher-resolution copy. If the original is slow, the prepared image can still be applied.
- If Android fails to return a refresh status, the app retries the status check and makes Refresh available again. A delayed startup download yields to a manual refresh.

## [1.2.20] - 2026-12-15

- The home screen and dialogs keep their porcelain-white surfaces, cream background and soft pink controls in either system appearance. App controls, mascot lines and refresh feedback now use English.

## [1.2.19] - 2026-12-15

- 首页、角色对话、彩蛋和通知统一使用简短中文；保留点击角色十次的作者彩蛋。日间与夜间使用配套的底色、控件和弹窗样式，主屏、锁屏仍按原颜色分组。

## [1.2.18] - 2026-12-15

- 首页刷新提示只显示简短结果，点开可查看原因和重试建议。升级前保存的失败说明也可查看。滑块说明缩为一行，候选图不再提前提示已换成高清。

## [1.2.17] - 2026-12-14

- 中图已经就绪时，慢高清下载的收尾不会继续拖住换图。主屏与锁屏共用高清等待时限，到时提交已经过排重的可用画面。

## [1.2.16] - 2026-12-14

- 在写入主屏或锁屏前重新核对作品和实际画面。预取中图与最终高清图均参与去重，后台和手动刷新同时选中同一作品时也会重新选图。
- 合并可验证的图源镜像记录；首次使用时从应用自己的撤销备份中补回仍可识别的旧图。保留原有壁纸、内容筛选和自动更新设置，不扫描手机相册。

## [1.2.15] - 2026-12-14

- 有同作品多档图时，先取预览与可用作壁纸的中图。切换时有界尝试对应的高清图；超时仍用该作品的中图，避免反复更换画面。
- 搜索和预取排除来源已标注的 AI 生成、AI 辅助和夸张造型。此前未经此规则检查的预取图在升级后失效，保留现有壁纸、设置和去重记录。此筛选使用来源信息，不是视觉鉴别。

## [1.2.14] - 2026-12-14

- 手动刷新会以实际解码成功的图片选源；搜索服务返回链接后，不再因此取消其他仍有机会下载的独立图源。双屏保留已获取的一张，另一张独立查找。
- PURE 无必选标签时加入作者 David Revoy 授权的 Pepper&Carrot 竖版插画。8 幅随包提供正式图和轻量预览；联网优先匹配偏好，备用作品同样受去重历史约束。详见 [作品与许可](docs/PEPPERCARROT_ART.md)。
- 修复点击预览图片切屏、正式图未解码时切回旧预览的问题。手动刷新失败原因留在首页。修正“足球”等必选词被单字别名错误替换的问题。

## [1.2.13] - 2026-12-14

- 手动 Refresh 找到有缩略图的作品时，可在首页先显示同一作品的小预览，再由正式壁纸接替。失败、切换或旧请求晚到时不会把临时预览写入系统、相册或已用历史。
- 手动刷新优先尝试适中的可用尺寸，并限制搜索和图片下载的等待时间。图源不可达时，本轮可重选其他作品或独立图片服务；有合格的预取图时仍优先使用。
- 修复部分被替换或丢失的后台任务记录可能让 Refresh 按钮长期不可点的问题。保留原有的 PURE、必选标签和定时设置。

## [1.2.12] - 2026-12-14

- PURE 模式加入 [Wallhaven](https://wallhaven.cc/) 的高清竖屏动漫原图。保留原图源和必选标签；没有必选标签时，偏好图源太慢或没结果可转用 Wallhaven。逐张复核分级、尺寸与历史。
- 双图模式现在可以在有网时准备两张不同的图。离线时只有完整、未过期且未展示过的一对才会应用；没有可用的一对时保留当前壁纸，联网后再填充。
- 解码不预先放大小图；裁剪按整像素对齐，选图优先考虑竖屏裁剪后能留下的细节。更换源图后，依旧使用已有的画面去重检查。
- 图片地址返回拒绝访问时可短暂跳过该作品。点开刷新频率可以看到最近一次定时尝试的时间和结果。

## [1.2.11] - 2026-12-14

- Danbooru、Moebooru 和 Gelbooru 按查询记住翻页位置；已见过当前页的作品时，可以继续寻找符合原条件的新图。
- 同一作品的下载地址全部返回 404 或 410 时，短暂跳过该作品并尝试另一张。短暂断网、服务器错误和下载超时不会把作品记为失效；下载失败也不会记入已用历史。
- 自动任务离线且没有可用预取图时，会为支持预取的模式保留联网补货任务；恢复网络后使用届时的偏好。
- 只有系统实际接受的壁纸才计入展示历史。部分成功和设置变更不再显示成一次完整的手动换图。

## [1.2.10] - 2026-12-10

- 预取槽碰撞不会消耗未展示的图片；独立锁屏会在系统写入前检查画面，只有系统已经接受的目标才会保存预览及历史。
- 搜索超时与无匹配分别处理，周期任务可在本周期内有限重试；Mix 搜索回退保持内容等级。
- 识别更多 Pixiv 镜像和尺寸的同一作品，在新候选中按质量挑选。滑块偏好可通过触摸、键盘或无障碍操作保存。

## [1.2.9] - 2026-12-10

### Fixed
- 图源按 URL 去重之外，新增图片内容指纹历史；即使 CDN 改写地址，重复壁纸也会在应用前被拒绝。
- 已用壁纸和 A/B 预取图会按画面指纹去重；过期预取仍按时效作废，重复候选会进入有限重试。

### Fixed
- 自动更新和预取会在所有图源候选中排除长期已用的图片；Pixiv 镜像按作品 ID 去重，最多保留 2,048 张近期记录。
- 预取图片超过 36 小时会丢弃并重新下载，避免参数相同的旧缓存被几周后再次应用。

## [1.2.8] - 2026-12-09

### Fixed
- 用预先下载的图片换壁纸时，只要系统已经接受一个目标，就保留该次结果；另一个目标或本地保存失败时，不再换第二张图覆盖已经成功的屏幕。

## [1.2.7] - 2026-12-09

### Fixed
- 正常网络优先走官方图片服务器；大原图失败后会尝试同一作品、同一页的较小版本。最后一个地址可以用完剩余下载时间。
- 周期任务入队时保存当前偏好和手动刷新次数。断网、下载失败或搜索超时且未应用壁纸时最多再试两次，不移动原定周期；过时的任务不会覆盖新选择。
- 下载诊断区分候选地址失败和总时限耗尽，只记录主机、错误类型、HTTP 状态或耗时。

## [1.2.6] - 2026-12-09

### Fixed
- 关闭自动换壁纸时，首页会明确显示已关闭；旁边保留的时间或间隔是已保存的偏好。
- 下载常见 Pixiv 镜像图片时，如果镜像不可用，会在有限的下载尝试中保留原图服务器作为备选。
- 修复只选锁屏时首页显示空白或旧桌面图的问题。保存和裁剪使用当前预览的图片；重复打开首页不会反复解码同一张图，解码失败也会保留原文件。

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

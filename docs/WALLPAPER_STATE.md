# Nyanpasu 壁纸状态规格

## 三态

| 值 | UI | 含义 |
|----|-----|------|
| 0 | 灰 | 关闭 |
| 1 | 粉 | 按钮颜色（与联动/独立无关） |
| 2 | 蓝 | 按钮颜色（与联动/独立无关） |

## 组合行为（唯一真相）

| 主屏 | 锁屏 | 模式 | 图片数 | Refresh |
|------|------|------|--------|---------|
| 关 | 关 | — | 0 | 禁止 |
| 开 | 关 | 仅主屏 | 1 | 搜 1 次 |
| 关 | 开 | 仅锁屏 | 1 | 搜 1 次 |
| **粉** | **粉** | **联动** | **1** | 搜 1 次 |
| **蓝** | **蓝** | **联动** | **1** | 搜 1 次 |
| **粉** | **蓝** | **双图** | **2** | 搜 2 次（必须 distinct） |
| **蓝** | **粉** | **双图** | **2** | 搜 2 次（必须 distinct） |

**规则**：同色 = 联动；异色 = 双图。粉蓝与蓝粉完全等价。

## 产品语义

| 动作 | 行为 |
|------|------|
| Refresh | 优先消费 fingerprint 匹配的 prepared item；cache miss 才联网 |
| 预取 buffer | 所有单图模式（Home-only、Lock-only、同色联动）维护 A/B 队列 |
| 自动换壁纸 | 与 Refresh 共用 prepared-first pipeline；无网时仍可应用本地 item |
| 异色双图 | 当前走并行冷路径；未来需要成对 manifest，不能消费单图槽 |

## 系统不变量

- **I1** 双图模式 ⇒ `dedupeKey(homeUrl) ≠ dedupeKey(lockUrl)`
- **I2** 双图模式 ⇒ apply 必须带 `lockBitmap`
- **I3** 任何写盘/apply ⇒ 在 `WallpaperWriteGuard` 内
- **I4** 双图预览锁屏 ⇒ 不 fallback 到 home 文件
- **I5** prepared item 的 fingerprint 必须与实时设置完全一致
- **I6** Lock 开启 ⇒ `lockOk` 必须为 true，Lock-only 也不能被默认成功值绕过
- **I7** 从联动切到异色双图 ⇒ 清除相同 lock 文件，并下载第二张
- **I8** 周期 ticker 只投递独立 apply 并始终成功；apply 的失败/退避不得改变 6/12/24 小时时钟
- **I9** urgent / complement 的设置快照变化 ⇒ apply 前返回 superseded，不提交旧配置
- **I10** prepared item 一旦解码或 apply 失败 ⇒ 文件、source URL 与 fingerprint 必须一起作废，再尝试下一槽

## 代码入口

- 语义：`WallpaperTargetMode`
- 编排：`AutoWallpaperTickWorker` / `WallpaperWorker` / `WallpaperJobRunner`
- 不变量：`WallpaperPipeline`
- Apply：`WallpaperApplier.applyForStates`
- Prepared 消费：`PreparedWallpaperApplier`
- 后台补槽：`BackgroundPrefetchScheduler`

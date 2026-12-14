# 搜索、质量与动态路由规格

## 目标

搜索管线同时保证四件事：

1. Required Tag 不改变用户语义。
2. 单个图源或稀有 Tag 不阻塞窗口。
3. 不同 API 的结果经过同一质量底线。
4. 路由依据当前网络实测表现，而不是猜测 VPN 国家。

## Tag 语义

| 类型 | 搜索顺序 | 允许回退 |
|------|----------|----------|
| Required | 完整组合、别名变体、R18 合法层级 | 不允许无标签图；无匹配返回 `NO_MATCH` |
| Preferred | 完整组合、单 Tag、fresh/any | 最后允许无标签图 |

稀有 Tag 的平衡点不是降低其权重，而是限制每层时间：总搜索预算 28 秒，子层 3-8 秒。超时会取消底层 OkHttp call，并保留当前壁纸。这样“搜不到”不会变成“搜到无关图”，也不会无限卡住。

Tag 按插入顺序保存为 JSON。prepared fingerprint 使用长度分隔的规范化字段做 SHA-256，避免分隔符碰撞，并保留 Preferred Tag 顺序。

## Provider 编排

```text
Lolicon primary ───────────────┐
       │ 550 ms 未完成         ├─ first qualified URL
       └─ 明确空结果则立即启动 ┤
Danbooru -> Moe/Gelbooru ─────┘
```

- primary 快速返回空时，不再固定等待 550 ms。
- URL 白名单与 recent 去重在 winner 选择前执行；快速但不合格的结果不会取消仍在运行的有效来源。
- 任一合格结果返回后取消 loser；父协程取消会继续向下传播。
- Danbooru 不使用已失效的 `order:random`，匿名查询超过两个普通 Tag 时直接跳过该请求。
- Gelbooru 多 Tag 使用空格表达交集，不把整个组合拼成一个下划线 Tag。
- TBIB 的旧式 `directory + image` 响应只按固定 HTTPS 路径安全组装，不接受任意文件路径。

## 质量规则

进入图片质量排名前，先按作品的 AI 标识和标签排除明确标注为 AI、AI 辅助或极端人体比例的作品。普通体型标签、角色姓名与画师国籍不在排除范围。Lolicon 重试仍启用服务端 AI 过滤；Booru 的敏感分级必须有实质标签；Wallhaven 搜索列表省略标签时仅为候选补查同一作品详情。未标注的特征不会被当作已识别。

所有 provider 使用 `SearchImageQuality`：

- 拒绝 GIF、WebM、MP4、极低分辨率资源。
- 综合有效像素、手机裁切保留率、纵向适配、文件体积与 original/regular/sample 档位评分。
- 受限或计费网络优先可用的 regular 资源；正常网络可选择更高质量 original。
- API 只在自己的候选池内随机选择接近最高分的窗口，避免永远重复同一张，同时不随机落到低质量尾部。

## 网络健康度

`EndpointHealthTracker` 只在内存中维护当前网络会话：

- reliability EWMA
- latency EWMA
- consecutive failures
- 3 次连续失败后的 30 秒起步熔断

网络、transport、validated 状态或系统代理变化会清空旧会话。Lolicon、Moe/Gelbooru API 与图片镜像均按健康度排序；存在可用候选时跳过熔断 host，全部熔断时只放行最早到期的一条探测。

## 延迟模型

1. 热路径：消费本地 prepared item，只做解码、系统 apply 与文件 promote。
2. 冷路径：28 秒搜索总预算 + 40 秒下载总预算；单下载候选 13 秒，最多 3 条。
3. 异色双图：主图下载与锁屏搜索/下载并行，但当前没有 pair prepared queue。

双图若要实现同样的即时体验，必须为每个槽保存 Home/Lock 两个文件、两个 source identity、fingerprint 和 ready marker；只有两张图均验证且 distinct 后才能发布。不能复用两个独立单图槽，否则会破坏成对事务语义。

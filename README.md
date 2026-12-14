<div align="center">
  <img src="app/src/main/ic_launcher-playstore.png" width="112" alt="Nyanpasu Wallpaper logo" />

  <h1>Nyanpasu Wallpaper</h1>

  <p><strong>解锁手机，再心动一次。</strong></p>
  <p>一款懂主屏与锁屏的 Android ACG 自动壁纸应用。</p>

  <p>
    <a href="https://github.com/FranklinNexus/Nyanpasu/releases/latest"><img src="https://img.shields.io/github/v/release/FranklinNexus/Nyanpasu?style=flat-square&color=ff80ab" alt="Latest release" /></a>
    <a href="https://github.com/FranklinNexus/Nyanpasu/releases/latest"><img src="https://img.shields.io/badge/Android-7.0%2B-3ddc84?style=flat-square" alt="Android 7.0+" /></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-4c8bf5?style=flat-square" alt="MIT License" /></a>
  </p>

  <p>
    <a href="https://github.com/FranklinNexus/Nyanpasu/releases/latest"><img src="https://img.shields.io/badge/下载最新版_APK-ff4081?style=for-the-badge&labelColor=252536" alt="Download latest APK" /></a>
  </p>

  <sub>永久免费 · 无广告 · 无统计 · 开源</sub>
</div>

## 这是什么？

Nyanpasu 会按照你的标签与内容偏好寻找图片，完成适合屏幕的裁切，并应用到主屏、锁屏或两者。它既可以手动刷新，也可以在后台定时更新；A/B 预下载队列让下一张壁纸尽可能即点即用，弱网或暂时离线时也有机会正常切换。

<div align="center">
  <img src="screenshots/01_main.jpg" width="24%" alt="Nyanpasu main screen" />
  <img src="screenshots/02_features.jpg" width="24%" alt="Tags and wallpaper modes" />
  <img src="screenshots/03_result.jpg" width="24%" alt="Wallpaper result" />
  <img src="screenshots/04_dual.jpg" width="24%" alt="Independent home and lock wallpapers" />
</div>

## 功能亮点

- **主屏 / 锁屏自由组合**：同色模式让两块屏幕共用一张图，异色模式分别寻找并应用不同图片，也可以只管理其中一块屏幕。
- **所见即所得预览**：缩放、拖动并调整构图，预览中的裁切就是最终壁纸效果。
- **Smart Tags**：Required Tag 始终作为硬约束；Preferred Tag 优先匹配，找不到时再有限回退。
- **三档内容偏好**：通过 Pure / Mix / NSFW 滑条调整搜索策略。
- **快速 Refresh**：优先使用已准备好的本地壁纸；未命中时自动完成搜索、下载、处理、应用与保存。
- **自动换图**：支持每天 7:00，或每 6 / 12 / 24 小时更新。
- **历史与保存**：最多撤销 5 次，并可将当前壁纸保存到系统相册。
- **网络自适应**：综合端点成功率、延迟与网络类型选择图片源，并为计量网络降低资源档位。
- **看板娘**：内置 200+ 条互动台词；连续点击 Logo 10 次还有彩蛋。
- **本地优先**：没有广告、分析 SDK 或账号系统；应用设置与壁纸文件保存在设备上。

### 双屏模式

| Home / Lock 组合 | 含义 | 结果 |
|:---:|:---|:---|
| 同为粉色或同为蓝色 | 同色联动 | 主屏与锁屏使用同一张壁纸 |
| 一粉一蓝 | 异色双图 | 主屏与锁屏分别使用不同壁纸 |
| 任一灰色 | 关闭该目标 | 只管理仍开启的屏幕 |

点击预览区域的 **Home / Lock** 标签可以切换当前预览。

手动 **Refresh** 时，图源提供缩略图就先在首页显示小预览。标为预览的图片还没有设置为系统壁纸；正式图片准备好后会自动替换。下载失败会恢复原预览，之后可再次刷新。有完整预取缓存时会直接使用。

PURE 模式还可以从 [Wallhaven 公共 API](https://wallhaven.cc/help/api) 取高清竖屏动漫原图。应用保留必选标签；无必选标签、原图源较慢或没结果时才启用这个备用来源。图片归原作者所有，使用与分享请参照[图源条款](https://wallhaven.cc/terms)。

无必选标签时，PURE 还可采用 David Revoy 的 [Pepper&Carrot](https://www.peppercarrot.com/en/artworks/artworks.html) 原创漫画角色插画。选集含彩绘和角色素描，一部分随应用提供；都使用相同的历史去重规则。作品采用 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) 许可，见[作品及署名](docs/PEPPERCARROT_ART.md)。

有网时应用会预备下次换图。异色双图需要缓存里有两张不同的新图才能在离线时同时更新；没有可用的一对就保留原壁纸，恢复联网后补充。点开自动更新的时间设置可查看最近一次定时尝试的结果。华为若长期没有新的尝试记录，请检查系统「应用启动管理」中是否允许 Nyanpasu 自启动和后台活动。

## 安装

1. 前往 [Releases](https://github.com/FranklinNexus/Nyanpasu/releases/latest)。
2. 下载最新版 `app-release.apk`。
3. 在 Android 设备上安装并授予需要的壁纸权限。
4. 选择目标屏幕与偏好，点击 **Refresh ✨**。

系统要求：Android 7.0（API 24）或更高版本。华为 / 荣耀设备建议关闭「杂志锁屏」，以免系统覆盖应用设置的锁屏壁纸。

> NSFW 模式可能返回不适合未成年人的内容，请根据所在地区规定与个人情况谨慎使用。

## 从源码构建

环境要求：JDK 17、Android SDK 34。

```bash
git clone https://github.com/FranklinNexus/Nyanpasu.git
cd Nyanpasu

# Linux / macOS
./gradlew assembleDebug

# Windows（使用独立输出目录，减少构建文件锁冲突）
.\scripts\build.ps1 -Test
```

主要技术栈：Kotlin、Android Views / View Binding、Coroutines、WorkManager、OkHttp、Coil、PhotoView 与 Material Components。

项目将构建产物写入 `.out/`。Release 签名配置请参考 [`keystore.properties.example`](keystore.properties.example)，请勿提交真实密钥或密码。

## 项目文档

- [更新日志](CHANGELOG.md)
- [贡献指南](CONTRIBUTING.md)
- [隐私政策](PRIVACY_POLICY.md)
- [壁纸状态与流水线约束](docs/WALLPAPER_STATE.md)
- [MIT License](LICENSE)

## 隐私

Nyanpasu 不收集个人信息，不包含广告或行为分析，也不会将壁纸历史上传到开发者服务器。搜索与下载壁纸时，应用会直接请求第三方图片 API 和图片托管服务；这些服务可能按照各自的隐私政策处理网络请求。完整说明见 [隐私政策](PRIVACY_POLICY.md)。

---

<div align="center">
  <p>Made with ❤ by <a href="https://WisdomEchoes.net">KuroshiMira</a> · <a href="https://t.me/FranklinNexus">Telegram</a></p>
  <p><em>Nyanpasu~ 锁屏见。(ﾉ&gt;ω&lt;)ﾉ</em></p>
</div>

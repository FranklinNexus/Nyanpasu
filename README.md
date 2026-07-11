<div align="center">
  <img src="app/src/main/ic_launcher-playstore.png" width="120" alt="Nyanpasu" />

  <h1>Nyanpasu Wallpaper</h1>

  <p><b>Nyanpasu~ (〃＾▽＾〃)</b></p>

  <p>
    <b>Unlock your phone. Fall in love again.</b><br/>
    解锁手机，再心动一次 —— 真正搞懂双屏壁纸的 ACG 壁纸 App
  </p>

  <p><i>每日自动换图 · 主屏 / 锁屏可联动可独立 · 永久免费 · 无广告 · 开源</i></p>

  <br/>

  <a href="https://github.com/FranklinNexus/Nyanpasu/releases/latest">
    <img src="https://img.shields.io/github/v/release/FranklinNexus/Nyanpasu?style=flat-square&color=FF80AB" alt="Latest Release">
  </a>
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/license-MIT-blue?style=flat-square" alt="License">
  </a>
  <a href="https://github.com/FranklinNexus/Nyanpasu/releases/latest">
    <img src="https://img.shields.io/badge/Android-7.0%2B-3DDC84?style=flat-square" alt="Android 7.0+">
  </a>

  <br/><br/>

  <a href="https://github.com/FranklinNexus/Nyanpasu/releases/latest">
    <img src="https://img.shields.io/badge/⬇_Download_APK-FF4081?style=for-the-badge&labelColor=1a1a2e" alt="Download APK">
  </a>

  <br/><br/>

  <sub>Free forever · No ads · No tracking · Open source</sub>

</div>

<br/>

## 📸 Gallery

<div align="center">
  <img src="screenshots/01_main.jpg" width="24%" alt="Main interface" />
  <img src="screenshots/02_features.jpg" width="24%" alt="Tags and modes" />
  <img src="screenshots/03_result.jpg" width="24%" alt="Applied result" />
  <img src="screenshots/04_dual.jpg" width="24%" alt="Dual-screen mode" />
  <br/><br/>
  <sub>主界面 · 标签与模式 · 实机效果 · 异色双图</sub>
</div>

<br/>

## ✨ 为什么选 Nyanpasu?

一句话：**帮你找图、裁图、设壁纸 —— 主屏和锁屏，要一样还是不一样，你说了算。**

### 🌸 双屏引擎 · Dual-Stream

| 按钮颜色 | 含义 | 效果 |
|:---:|:---|:---|
| **粉 Pink** | 同色联动 | 主屏 & 锁屏用**同一张**壁纸 |
| **蓝 Blue** | 异色双图 | 主屏 & 锁屏**各一张**，按 Pixiv 去重 |
| **灰 Off** | 关闭 | 不自动管理该屏 |

> 点预览上的 **Home / Lock** 可切换预览；所见即所得，裁切后就是最终壁纸。

### 核心功能

| | 功能 | 说明 |
|:---:|:---|:---|
| 🖼️ | **WYSIWYG 预览** | 双指缩放、拖动构图；预览框里什么样，手机上就什么样 |
| 🔍 | **Smart Tags** | **Required 🔒** 始终保留语义；**Preferred** 优先匹配、无结果再回退 |
| ☁️ | **口味滑条** | Pure / Mix / NSFW 三档，随滑条调节搜图策略 |
| 🤖 | **看板娘** | 200+ 台词，会接 tag 梗；连点 Logo **10 次**有彩蛋 🎉 |
| ⚡ | **Refresh** | 优先即时应用后台 prepared item；未命中时再联网搜索 |
| ⏰ | **自动换图** | 每天 **7:00**，或每 **6 / 12 / 24** 小时 |
| 🔙 | **Undo & 保存** | 最多回退 5 张历史；一键存相册 |
| 🛡️ | **隐私** | 无广告、无统计、不上传云端；图只存本机 → [Privacy Policy](PRIVACY_POLICY.md) |
| 📱 | **OEM 适配** | 针对小米 / 华为 / OPPO / vivo 等做了壁纸写入兼容 |

<br/>

## 📥 下载 · Download

**30 秒上手：**

1. 打开 **[Releases → Latest](https://github.com/FranklinNexus/Nyanpasu/releases/latest)**
2. 下载 **`app-release.apk`**
3. 安装 → 授予壁纸权限 → 点 **Refresh ✨**

> **华为 / 荣耀用户：** 建议关闭「杂志锁屏」，效果更好。  
> **系统要求：** Android 7.0（API 24）及以上

<br/>

## 🛠 开发者 · Developers

Kotlin · Coroutines · WorkManager · Coil · Material 3

```bash
git clone https://github.com/FranklinNexus/Nyanpasu.git
cd Nyanpasu

# Linux / macOS
./gradlew assembleDebug

# Windows（推荐，避免 R.jar 锁定）
.\scripts\build.ps1 -Test
```

Release 构建与签名说明见 [`keystore.properties.example`](keystore.properties.example) · 变更记录 [`CHANGELOG.md`](CHANGELOG.md) · 贡献 [`CONTRIBUTING.md`](CONTRIBUTING.md)

---

<div align="center">

**Made with ❤ by [KuroshiMira](https://WisdomEchoes.net)** · [Telegram](https://t.me/FranklinNexus)

*Nyanpasu~ 锁屏见。(ﾉ>ω&lt;)ﾉ*

</div>

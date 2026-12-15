<h1 align="center">Nyanpasu</h1>

<p align="center">
  <em>A little wallpaper nook</em><br>
  Anime wallpapers for Android 7.0 and up. Pick one for both screens, or give each its own.
</p>
<p align="center">
  <a href="https://github.com/FranklinNexus/Nyanpasu/releases/latest">Published APK (1.2.5)</a> ·
  <a href="https://github.com/FranklinNexus/Nyanpasu/tree/ui/compact-home-hints">Preview source (1.2.21)</a> ·
  <a href="#build-it-yourself">Build from source</a>
</p>

<p align="center">
  <a href="docs/images/home-preview.png"><img src="docs/images/home-preview.png" alt="Nyanpasu after Refresh: Pepper and her cat fly above the clouds. Home is selected and Lock is off." width="320"></a>
  <br>
  <sub>Captured in an Android emulator after tapping <strong>Refresh</strong> in 1.2.20.</sub><br>
  <sub>From the app’s offline collection: <a href="https://www.peppercarrot.com/0_sources/0ther/artworks/hi-res/2016-02-24_vertical-cover_remake_by-David-Revoy.jpg"><em>Vertical cover remake</em></a> (2016) by David Revoy · <a href="https://creativecommons.org/licenses/by/4.0/">CC BY 4.0</a>. The app crops the artwork to fit.</sub>
</p>

## Your first wallpaper

1. Tap **Home** or **Lock** to cycle through **heart**, **star** and **off**. Two hearts or two stars share one wallpaper. A heart and a star get different pictures. Leave a screen off to keep its current wallpaper.
2. Choose **Pure** for all-ages artwork. Add a tag if you have something in mind: **Required** keeps it in the search; **Preferred** leaves room for other results.
3. Tap **Refresh**. If a matching picture is ready on your device, **Quick preview** shows it while the app checks for a sharper copy. Otherwise, you may see a thumbnail as the wallpaper downloads. Once it’s set, tap the picture to switch between the Home and Lock previews.

## Make it yours

**Choose what you see.** The **Pure**, **Mix** and **Adult** buttons set the content rating. The slider below them adjusts the character build you prefer; choose **Any build** to leave it open. Save a favorite to your gallery, or use **Restore** to bring back a previous wallpaper.

**Wake up to a new picture.** Turn on **Auto-refresh**, then pick **Daily at 07:00** or **Every 6, 12 or 24 hours**. Open the schedule again to see when it last ran and what happened. Nyanpasu prepares pictures ahead of time while online, so it can still change your wallpaper offline if a matching picture is ready.

*Psst… tap the mascot ten times for a surprise.*

## Build it yourself

To build the interface pictured above, clone the [preview branch](https://github.com/FranklinNexus/Nyanpasu/tree/ui/compact-home-hints). If you already cloned the default branch, run `git fetch origin` and `git switch ui/compact-home-hints` in your checkout.

```sh
git clone --branch ui/compact-home-hints https://github.com/FranklinNexus/Nyanpasu.git
cd Nyanpasu
```

With JDK 17 and Android SDK 34 installed, run the Gradle wrapper:

| macOS / Linux | Windows PowerShell |
| --- | --- |
| `sh ./gradlew :app:assembleDebug` | `.\gradlew.bat :app:assembleDebug` |

The debug APK is at `.out/app/outputs/apk/debug/app-debug.apk`.

## Privacy & artwork

No account, ads or analytics. Wallpaper history stays on your device. Searches and downloads go directly to third-party image services, which can see your IP address and search terms. See the [privacy policy](https://github.com/FranklinNexus/Nyanpasu/blob/ui/compact-home-hints/PRIVACY_POLICY.md) for details.

The software uses the [MIT license](LICENSE). Wallpapers keep their artists’ licenses. Nyanpasu also includes a collection of *Pepper&Carrot* illustrations by **David Revoy**, licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). See the [collection credits](https://github.com/FranklinNexus/Nyanpasu/blob/ui/compact-home-hints/docs/PEPPERCARROT_ART.md) for the originals.

[Changelog](https://github.com/FranklinNexus/Nyanpasu/blob/ui/compact-home-hints/CHANGELOG.md) · [How wallpaper selection works](https://github.com/FranklinNexus/Nyanpasu/blob/ui/compact-home-hints/docs/SEARCH_PIPELINE.md) · [Contributing](CONTRIBUTING.md)

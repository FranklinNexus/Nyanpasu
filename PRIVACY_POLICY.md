# Privacy Policy for Nyanpasu Wallpaper

**Last updated:** December 14, 2026

## Summary

Nyanpasu Wallpaper does not run an account service, advertising service, analytics
service, or developer-operated backend. The developer does not intentionally collect
or receive personal data from the app.

The app does contact third-party image APIs and image hosts to search for and download
wallpapers. Those services necessarily receive normal network metadata such as your IP
address, TLS connection metadata, and HTTP headers. Search requests can also contain the
tags and content mode that you selected.

## Data handled on your device

The app stores the following data locally:

- Home and lock-screen target settings, automatic-update settings, content mode, and tags.
- Recently used source URLs, used only to reduce duplicate wallpapers.
- Downloaded, prepared, current, and up to five historical wallpaper images.
- WorkManager identifiers and timestamps used to recover background jobs.
- The time and result of the latest automatic wallpaper attempt, shown in the scheduling dialog.
- Short-lived endpoint latency and reliability measurements. These remain in memory and
  are cleared when the active network session changes or the process exits.

The app does not upload this local state to the developer. Android cloud backup and
device-transfer backup are explicitly disabled for the app's preferences and wallpaper
files.

## Third-party network services

Depending on content mode, availability, and network conditions, the app may contact:

- Lolicon API and Pixiv/Pixiv image hosts.
- Danbooru.
- Wallhaven's public [search API](https://wallhaven.cc/help/api) and its original-image CDN for optional SFW anime results. No Wallhaven account or API key is used.
- David Revoy's [Pepper&Carrot gallery](https://www.peppercarrot.com/en/about/index.html#license) serves optional character illustrations and previews directly. These requests specify a curated image filename; no tags, wallpaper history, or account details are sent to the artist. Some portraits are packaged with the app and can be read locally.
- Konachan and Yande.re.
- Safebooru, TBIB, and Xbooru.
- Approved HTTPS image mirrors or CDNs used as download fallbacks.

Requests may disclose:

- Your public IP address and ordinary connection metadata.
- The app's User-Agent and the requested API/image URL.
- Search tags, rating/content mode, style filters, and pagination parameters.

These services are independent data controllers and apply their own privacy and
retention policies. Nyanpasu does not send advertising identifiers, contacts, precise
location, account credentials, or a developer-generated device identifier.

All app-generated API and image requests use HTTPS. A VPN, proxy, DNS provider, device
vendor, or network operator may still observe connection metadata according to its own
policies.

## Permissions

- **INTERNET**: Search for and download wallpapers.
- **ACCESS_NETWORK_STATE**: Avoid unnecessary network work and adapt source ordering.
- **SET_WALLPAPER**: Apply images through Android's WallpaperManager.
- **RECEIVE_BOOT_COMPLETED**: Restore automatic updates after reboot or app upgrade.
- **POST_NOTIFICATIONS** (Android 13+, optional): Notify you after an automatic update.
  Automatic updates can still run if this permission is denied.
- **SCHEDULE_EXACT_ALARM** (Android 12+, optional): Run the daily 7:00 schedule more
  precisely. If denied, the app uses WorkManager and execution may be delayed.
- **WRITE_EXTERNAL_STORAGE** (Android 9 and earlier, optional): Save a wallpaper to the
  public Pictures folder after you press Save. Android 10+ uses MediaStore without this
  permission.

## Retention and deletion

- Prepared and current wallpapers remain until replaced, app data is cleared, or the app
  is uninstalled.
- The undo stack keeps at most five entries. Unreferenced history files older than seven
  days are removed.
- Preferences remain until app data is cleared or the app is uninstalled.
- In-memory endpoint health data is not persisted.

To remove all local data, open Android Settings > Apps > Nyanpasu > Storage and choose
Clear data, or uninstall the app. Images that you explicitly saved to Pictures/Nyanpasu
are public media files and must be deleted from your gallery or file manager.

## Logs and diagnostics

The app writes operational messages to Android Logcat for local debugging. It does not
upload logs automatically. Do not include unrelated device logs when filing a public bug
report; review them before sharing.

## Children's privacy and content

The app is not directed to children. Pure mode applies conservative filters, but public
third-party image sources cannot be guaranteed to classify every image correctly. Mix
and NSFW modes may return adult or otherwise sensitive material.

## Open source and contact

The implementation can be reviewed at
[FranklinNexus/Nyanpasu](https://github.com/FranklinNexus/Nyanpasu).

Questions or privacy reports can be sent through:

- [GitHub Issues](https://github.com/FranklinNexus/Nyanpasu/issues)
- [Telegram @FranklinNexus](https://t.me/FranklinNexus)
- [Wisdom Echoes](https://WisdomEchoes.net)

Material changes to this policy will be recorded in the repository and reflected by the
date above.

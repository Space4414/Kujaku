# 🦚 Kujaku

<p align="center">
  <img src="https://raw.githubusercontent.com/Space4414/Kujaku/main/app/src/main/res/drawable-nodpi/kujaku_logo.png" width="150" alt="Kujaku peacock logo"/>
</p>

<p align="center">
  <strong>A manga reader and AniList client for Android, with built-in manga sources and anime progress tracking.</strong><br/>
  <sub>Built on Dantotsu, with support for older Android phones and no mandatory extensions.</sub>
</p>

<p align="center">
  <a href="https://github.com/Space4414/Kujaku/actions/workflows/beta.yml">
    <img src="https://img.shields.io/github/actions/workflow/status/Space4414/Kujaku/beta.yml?branch=main&style=for-the-badge&logo=github-actions&label=Build" alt="Build status"/>
  </a>
  <img src="https://img.shields.io/badge/Android-5.0%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 5.0 and newer"/>
  <img src="https://img.shields.io/badge/Kotlin-100%25-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin"/>
  <img src="https://img.shields.io/badge/License-UPL-8A2BE2?style=for-the-badge" alt="Unabandon Public License"/>
</p>

<p align="center">
  <a href="https://github.com/Space4414/Kujaku/releases"><img src="https://img.shields.io/github/downloads/Space4414/Kujaku/total?style=for-the-badge&logo=github&label=Downloads" alt="Total release downloads"/></a>
  <img src="https://img.shields.io/badge/Manga-Reader-087E8B?style=for-the-badge&logo=bookstack&logoColor=white" alt="Manga reader"/>
  <img src="https://img.shields.io/badge/AniList-Tracking-02A9FF?style=for-the-badge&logo=anilist&logoColor=white" alt="AniList tracking"/>
  <img src="https://img.shields.io/badge/Anime-Progress%20Tracking-4B3F72?style=for-the-badge" alt="Anime progress tracking"/>
</p>

<p align="center">
<a href="https://ylat.app/proof/kujaku/featured"><img src="https://ylat.app/badge/kujaku/featured.sticker.svg" alt="YLAT: 7 Yos (listed)" width="257" height="54"></a>
</p>

---

## What is Kujaku?

**Kujaku** is an open-source Android app for reading manga and tracking anime and manga progress through AniList. It's built on top of [Dantotsu](https://github.com/rebelonion/Dantotsu), syncs anime and manga progress with your AniList account, and comes with manga sources already built in, so you can start reading without hunting for extensions, this was done especially for Android 5-7 devices that don't support installing modern extensions.

It's a personal project that I decided to share with the community, so expect an app that's made with care but still growing. This is another **vibe-coded** project of mine so nothing is guaranteed but I'll try.


## Features

- ✨ **Smooth, polished UI** that's easy on the eyes.
- 📚 **Built-in manga sources** through Kotatsu Parsers Redo. No extensions needed, and the sources keep getting updates as the upstream project updates.
- 🔌 **Extension support** for people who still want to use them (see [Known issues](#known-issues--roadmap)).
- 🔖 **AniList integration** to track manga reading and anime watching progress.
- 👤 **MyAnimeList** and **Discord Rich Presence** support. Your Discord profile shows what you're reading as *Watching Kujaku*.
- ⬇️ **Downloads** for supported media.
- 🎨 **Themes and appearance customization.**
- ⚙️ **Reader and app settings** to set things up your way.
- 📱 **Works on Android 5.0 and up**, including older phones.

Feature availability may depend on external services, sources, and your device.

## Screenshots

<p align="center"><sub>Tap a section to expand it.</sub></p>

<details>
<summary><b>🎨 UI</b> <sub>· 4 screenshots</sub></summary>

<table width="100%">
<tr>
<td align="center" width="25%"><img src="screenshots/UI/UI%201.png" width="100%" alt="UI 1"/><br/><sub>UI 1</sub></td>
<td align="center" width="25%"><img src="screenshots/UI/UI%202.png" width="100%" alt="UI 2"/><br/><sub>UI 2</sub></td>
<td align="center" width="25%"><img src="screenshots/UI/UI%203.png" width="100%" alt="UI 3"/><br/><sub>UI 3</sub></td>
<td align="center" width="25%"><img src="screenshots/UI/UI%204.png" width="100%" alt="UI 4"/><br/><sub>UI 4</sub></td>
</tr>
</table>

</details>

<details>
<summary><b>📴 Local Mode</b> <sub>· 2 screenshots</sub></summary>

<table width="100%">
<tr>
<td align="center" width="50%"><img src="screenshots/Local%20Mode/Local%20Mode%201.png" width="100%" alt="Local Mode 1"/><br/><sub>Local Mode 1</sub></td>
<td align="center" width="50%"><img src="screenshots/Local%20Mode/Local%20Mode%20Homescreen.png" width="100%" alt="Local Mode Homescreen"/><br/><sub>Local Mode Homescreen</sub></td>
</tr>
</table>

</details>

<details>
<summary><b>📚 Kotatsu Sources</b> <sub>· 3 screenshots</sub></summary>

<table width="100%">
<tr>
<td align="center" width="33%"><img src="screenshots/Kotatsu%20Sources/Kotatsu%20Source%20UI%201.png" width="100%" alt="Kotatsu Source UI 1"/><br/><sub>Kotatsu Source UI 1</sub></td>
<td align="center" width="33%"><img src="screenshots/Kotatsu%20Sources/Kotatsu%20Source%20UI%202.png" width="100%" alt="Kotatsu Source UI 2"/><br/><sub>Kotatsu Source UI 2</sub></td>
<td align="center" width="33%"><img src="screenshots/Kotatsu%20Sources/Kotatsu%20Source%27s%20List.png" width="100%" alt="Kotatsu Source's List"/><br/><sub>Kotatsu Source's List</sub></td>
</tr>
</table>

</details>

<details>
<summary><b>📖 Manga Page &amp; Manga Reader</b> <sub>· 5 screenshots</sub></summary>

<table width="100%">
<tr>
<td align="center" width="33%"><img src="screenshots/Manga%20Page%20%26%20Manga%20Reader/Manga%20Page.png" width="100%" alt="Manga Page"/><br/><sub>Manga Page</sub></td>
<td align="center" width="33%"><img src="screenshots/Manga%20Page%20%26%20Manga%20Reader/Manga%20Reader%201.png" width="100%" alt="Manga Reader 1"/><br/><sub>Manga Reader 1</sub></td>
<td align="center" width="33%"><img src="screenshots/Manga%20Page%20%26%20Manga%20Reader/Manga%20Reader%202.png" width="100%" alt="Manga Reader 2"/><br/><sub>Manga Reader 2</sub></td>
</tr>
<tr>
<td align="center" width="33%"><img src="screenshots/Manga%20Page%20%26%20Manga%20Reader/Reader%20Settings%201.png" width="100%" alt="Reader Settings 1"/><br/><sub>Reader Settings 1</sub></td>
<td align="center" width="33%"><img src="screenshots/Manga%20Page%20%26%20Manga%20Reader/Reader%20Settings%202.png" width="100%" alt="Reader Settings 2"/><br/><sub>Reader Settings 2</sub></td>
<td width="33%"></td>
</tr>
</table>

</details>

<details>
<summary><b>📊 Anilist Stats, Tracking &amp; List Editor</b> <sub>· 6 screenshots</sub></summary>

<table width="100%">
<tr>
<td align="center" width="33%"><img src="screenshots/Anilist%20Stats%2C%20Tracking%20%26%20List%20Editor/List%20Editor.png" width="100%" alt="List Editor"/><br/><sub>List Editor</sub></td>
<td align="center" width="33%"><img src="screenshots/Anilist%20Stats%2C%20Tracking%20%26%20List%20Editor/Overall%20Stats.png" width="100%" alt="Overall Stats"/><br/><sub>Overall Stats</sub></td>
<td align="center" width="33%"><img src="screenshots/Anilist%20Stats%2C%20Tracking%20%26%20List%20Editor/User%27s%20Activity.png" width="100%" alt="User's Activity"/><br/><sub>User's Activity</sub></td>
</tr>
<tr>
<td align="center" width="33%"><img src="screenshots/Anilist%20Stats%2C%20Tracking%20%26%20List%20Editor/User%27s%20Anime%20List.png" width="100%" alt="User's Anime List"/><br/><sub>User's Anime List</sub></td>
<td align="center" width="33%"><img src="screenshots/Anilist%20Stats%2C%20Tracking%20%26%20List%20Editor/User%27s%20Detailed%20Stats.png" width="100%" alt="User's Detailed Stats"/><br/><sub>User's Detailed Stats</sub></td>
<td align="center" width="33%"><img src="screenshots/Anilist%20Stats%2C%20Tracking%20%26%20List%20Editor/User%27s%20Manga%20List.png" width="100%" alt="User's Manga List"/><br/><sub>User's Manga List</sub></td>
</tr>
</table>

</details>

<details>
<summary><b>💬 Discord Rich Presence</b> <sub>· 1 screenshot</sub></summary>

<p align="center">
<img src="screenshots/screenshot%2014.png" width="60%" alt="Discord Rich Presence"/><br/><sub>Discord Rich Presence</sub>
</p>

</details>

## Known issues & roadmap

Kujaku is almost ready for its first stable release, but a few things are still not working properly, and I'd rather be upfront about them:

- ℹ️ **Anime streaming** is not part of Kujaku's stable or beta builds. Anime progress tracking remains available through AniList.
- ⚠️ **Installed manga extensions** may not work reliably. Built-in sources are separate.
- ⏳ **Novel reading** is planned.

**Plan:** Improve manga reading and extension compatibility. If you find bugs, please [open an issue](https://github.com/Space4414/Kujaku/issues/new).

## Manga source integration

Kujaku integrates **[Kotatsu Parsers Redo](https://github.com/clquwu/kotatsu-parsers-redo)** as a built-in manga source. This is the parser layer that lets the app reach supported manga websites without needing any extension installed.

When Kotatsu Parsers Redo gets updates, Kujaku can pick them up too. Source availability still depends on the upstream project and on the individual websites, so a source can break at any time when a site changes.

## Get Kujaku

Choose the build that fits your needs.

- **Stable:** Public manga-only releases, when available.
- **Beta:** Manga-only prereleases for testing upcoming versions.
- **Alpha:** Development builds with experimental features, including anime functionality. Not intended for everyday use.

Download published stable and beta builds from [GitHub Releases](https://github.com/Space4414/Kujaku/releases). Alpha builds are for development and are not published as release downloads.



## Also check out this : 
<p align="center">
  <img src="https://raw.githubusercontent.com/TsukiAndroid/Tsuki/refs/heads/devel/screenshots/icon.png" width="120" alt="Tsuki Logo"/>
</p>

[Tsuki](https://github.com/TsukiAndroid/Tsuki),
It's another manga reading app of mine that was based on Yukimi and Futon with **UI enhancements** and **Browser Source**.

## Build from source

Kujaku is an Android project built with Kotlin and Gradle.

### Requirements

- JDK 17
- Android SDK
- Android Studio (recommended)

### Build the F-Droid Alpha variant

```bash
git clone https://github.com/Space4414/Kujaku.git
cd Kujaku
chmod +x gradlew
./gradlew assembleFdroidAlpha
```

The generated APK is placed under:

```text
app/build/outputs/apk/
```

Other variants are configured in `app/build.gradle`. Google-flavor builds may require a matching Firebase configuration.

## Content, extensions, and responsibility

Kujaku is an application, not a content host. It does not host or distribute manga, anime, or other copyrighted media.

External websites, repositories, extensions, and add-ons are operated by third parties. Kujaku does not control their content, availability, accuracy, or security. Extensions may execute code on your device, so only use sources you trust.

Users are responsible for making sure their use of the app and any third-party sources follows applicable laws and service terms.

## Contributing

Bug reports, ideas, documentation fixes, and pull requests are all welcome.

- [Report a bug](https://github.com/Space4414/Kujaku/issues/new)
- [Browse open issues](https://github.com/Space4414/Kujaku/issues)
- [Browse pull requests](https://github.com/Space4414/Kujaku/pulls)

When reporting a bug, please include your Android version, the app build/version, the steps to reproduce it, and logs or screenshots if you can.

## Repository activity

<p align="center">
  <a href="https://star-history.com/#Space4414/Kujaku&Date">
    <img src="https://api.star-history.com/svg?repos=Space4414/Kujaku&type=Date" width="100%" alt="Kujaku star history"/>
  </a>
</p>

<p align="center">
  <img src="https://visitor-badge.laobi.icu/badge?page_id=Space4414.Kujaku&left_color=333333&right_color=8A2BE2" alt="Repository visitor counter"/>
</p>

## Credits

Kujaku wouldn't exist without the work of other open-source developers. Big thanks to:

- **[Dantotsu](https://github.com/rebelonion/Dantotsu)**: the original project Kujaku is based on.
- **[Kotatsu Parsers Redo](https://github.com/clquwu/kotatsu-parsers-redo)**: the built-in manga source/parser library.

Please visit their repositories for source code, licenses, and contributor information.

## License

Kujaku is distributed under the **Unabandon Public License (UPL)**. The UPL incorporates GPL-3.0 terms and adds a public-source availability requirement. Read [LICENSE.md](LICENSE.md) for the complete license text.

---

<p align="center">
  <strong>Made with persistence, curiosity, and 🦚.</strong><br/>
  <sub>Kujaku is an independent project and is not an official Dantotsu or Kotatsu product.</sub>
</p>

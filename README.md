# App Drawer

A personal app store for the Android apps **you** build. Upload an APK from your phone, and App Drawer
tracks versions, shows "update available", and installs/updates your apps — all from one place.

- **Native Kotlin + Jetpack Compose** (Material 3, dynamic colors, light/dark).
- **No server.** A GitHub repo is the backend: `catalog.json` holds metadata, and every app version is a
  GitHub Release whose asset is the APK (versions = git tags). Works with **private** repos.
- **Install & update** through Android's `PackageInstaller` (SHA-256 verified downloads, progress, "Update all").
- **Background update check** (~every 6 h) with a notification.
- **Manage from the app**: upload new apps/versions, edit details, delete versions, remove apps.

## Screens

| Tab | What it does |
| --- | --- |
| Home | Catalog connection status, "Upload app or new version", your apps at a glance |
| Apps | Everything in the catalog with Install / Update / Open; search |
| Updates | Apps with a newer version than the installed one, **Update all**, up-to-date list |
| Settings | Catalog repo + GitHub token, background checks, install permission |
| App detail | Version history with changelogs, install a specific version, uninstall, edit/delete |

## One-time setup

1. **Create the catalog repo** on GitHub, e.g. `app-drawer-catalog` (private is fine). Tick *Add a README*
   so it has a `main` branch. App Drawer creates `catalog.json` itself.
2. **Create a fine-grained personal access token** (GitHub > Settings > Developer settings): limit it to the
   catalog repo, permission **Contents: Read and write**. (Read-only is enough on a device that only installs.)
3. **Build & install App Drawer**: push this repo, let the `Build` workflow run (or tag `v0.1.0`), download the
   APK from the run's artifacts / the release, and install it. Allow "install unknown apps" when asked.
4. Open **Settings**, enter owner / repo / token, tap **Save & connect**.
5. **Home > Upload app or new version**, pick an APK, add a description/changelog, **Publish**.

From then on: build a new version of any of your apps (higher `versionCode`), upload it from the phone, and
every device with App Drawer sees the update.

### Keep App Drawer itself updatable

Android only upgrades an app if the new APK is signed with the **same key**. Run
`scripts/make-keystore.sh` once, store the four values it prints as repository secrets
(`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`), and back up the `.jks`.
You can then upload App Drawer's own APK into the catalog and it will update itself like any other app.
The same rule applies to your own apps: always sign them with a consistent key.

## Catalog format (`catalog.json`)

```json
{
  "schema": 1,
  "apps": [{
    "packageName": "com.example.game",
    "name": "My Game", "description": "…", "category": "Games",
    "iconPng": "<base64 96px png extracted from the APK>",
    "versions": [{
      "versionName": "1.2.0", "versionCode": 12,
      "tag": "com.example.game-v1.2.0", "releaseId": 1, "assetId": 2,
      "assetName": "My_Game-1.2.0.apk", "size": 12345678,
      "sha256": "…", "changelog": "…", "publishedAt": "2026-12-08T10:00:00Z"
    }]
  }]
}
```

## Build locally

```bash
export ANDROID_HOME=/path/to/android-sdk   # platforms;android-35, build-tools;35.0.0
./gradlew assembleDebug                    # app/build/outputs/apk/debug/
```

## Apps found automatically in your repositories

App Drawer scans every repository of your GitHub account (Settings → *Your GitHub*). Any repo whose
**GitHub Releases** contain an `.apk` appears as an app, and each new release shows up as an update —
nothing to register.

- **Token:** create a fine-grained token with *Repository access: All repositories* and
  *Contents: Read-only*, and paste it into *Read-only token*. Without it only public repos are seen.
- **How an APK is identified:** if the release also carries an `app-drawer.json`
  (`{"packageName","versionCode","versionName","label","sha256","apk"}`) it is used. Otherwise App Drawer
  downloads the newest APK once, reads it, and caches the result by asset id.
- Drafts, pre-releases, forks and archived repos are skipped. A release with several APKs uses the
  non-debug one; per-ABI splits need an `app-drawer.json` naming the APK (or a `universal` APK).
- Releases in an app's own repo are never deleted from App Drawer; *Hide from App Drawer* in an app's
  menu hides it on this phone only (Settings → *Hidden apps* to show it again).
- **Signing:** an update installs only if it is signed with the same key as the installed app.

## Auto-publish from CI (no manual upload)

`publish-apk/` is a reusable GitHub Action. Add a step to any of your app repos and every tagged release shows up in
App Drawer by itself (release + `catalog.json` entry, same format the app writes):

```yaml
- uses: ofir5nisimi/app-drawer/publish-apk@main
  with:
    apk: app/build/outputs/apk/release/app-release.apk
    catalog-repo: ofir5nisimi/app-drawer-catalog
    catalog-token: ${{ secrets.CATALOG_TOKEN }}   # fine-grained token: Contents read/write on the catalog repo
    changelog: "What's new"
    name: My App            # optional; only used the first time
```

It rejects a `versionCode` that is already published and deletes the half-created release if an upload fails.
Every app must be signed with the same key on every release, or Android will refuse the update.

## Silent installs with Wireless debugging (Android 11+)

App Drawer embeds an ADB client ([libadb-android](https://github.com/MuntashirAkon/libadb-android)) and talks to
your phone's own Wireless debugging daemon, so installs and updates need **no confirm dialog**.

One-time setup (Settings > Wireless ADB):
1. Connect to Wi-Fi. In *Developer options* turn on **Wireless debugging**.
2. Tap **Pair device with pairing code** — a 6-digit code appears.
3. In App Drawer tap **Pair via notification**, pull down the notification and type the code there
   (Android closes the pairing dialog if you leave it, which is why the code is entered in a notification).
   Alternative: use split-screen and type the dialog's *port* and *code* into the fields in Settings.
4. Tap **Test connection**. Pairing switches **Install with Wireless ADB** on by itself.

Installs then run `cmd package install -r --user <your user> -S <size> -i com.appdrawer` over ADB. `--user` keeps
the install in your own profile: without it the shell installs for every user, a work profile included.
If Wireless debugging is unreachable, App Drawer falls back to the normal installer, but only where that
installer is allowed; otherwise it shows the Wireless ADB error.

After the first connection App Drawer grants itself `WRITE_SECURE_SETTINGS` over ADB (allowed for development
permissions), so when Android turns Wireless debugging off (Wi-Fi change, restart) App Drawer switches it back on
by itself while you are on Wi-Fi.

### Installs without Wi-Fi

Wireless debugging itself needs Wi-Fi, so on the first connection App Drawer also starts a small helper process
(`InstallHelper`, run by the ADB shell through `app_process`). From then on installs go through the helper and work
on mobile data too, even after App Drawer was closed or updated.

- **After a phone restart** the helper is gone: open App Drawer once on Wi-Fi (Home shows a card with **Turn on**).
- **USB debugging stays on.** Android stops the helper together with its debugging service, which happens when both
  kinds of debugging are off, so App Drawer switches USB debugging on. To avoid that, turn off *Settings > Wireless
  ADB > Also without Wi-Fi*; installs then need Wi-Fi. That switch does not turn USB debugging off again.
- The helper only installs APKs and never runs commands it is sent. It listens on 127.0.0.1, which every app on the
  phone can reach, so each connection starts with both sides proving that they know a random key which App Drawer
  keeps in its private storage.

### Phones with a work profile

A work profile's IT policy can block "Install unknown apps" for App Drawer
(`DISALLOW_INSTALL_UNKNOWN_SOURCES` / `..._GLOBALLY`). Installs over Wireless debugging are not blocked by it,
because Android treats them as `adb install`. App Drawer detects the policy and, instead of sending you to the
blocked settings screen, shows **Install with Wireless debugging → Set up**. Only a policy that also disables
debugging (`DISALLOW_DEBUGGING_FEATURES`) stops this, and App Drawer says so.

## Opening APK files from other apps

Tap an APK in a chat or file manager and pick **App Drawer** under "Open with". A card shows the app, its version and
what it replaces; after a tap on **Install** / **Update** it is installed the same way as the apps in the list, so also
without Wi-Fi and on phones with a work policy. This can update App Drawer itself.

Installs can be silent and any app can open this card, so nothing is installed before that tap, and other apps can't
draw over the card (`HIDE_OVERLAY_WINDOWS`, Android 12+). The file is copied first: what you see is what gets installed.

## Notes & limits

- Without Wireless ADB, installs show Android's confirm dialog once per install/update.
- The ADB library comes from JitPack (`com.github.MuntashirAkon:libadb-android`), Apache-2.0 option.
- Conscrypt is bundled on purpose: pairing needs `exportKeyingMaterial`, and newer Android versions block apps from
  their private copy of it. `scripts/test_app_apk.py` checks it is really in the built APK.
- Android doesn't allow installing an *older* versionCode over a newer one, so old versions can be browsed
  but only newer ones can be installed.
- Single `.apk` files only for now (no `.apks`/`.xapk` bundles).
- The GitHub token is kept in app-private storage (backups are disabled). Use a repo-scoped token.
- `catalog.json` is read through the GitHub Contents API (1 MB limit ≈ 100+ apps with icons).

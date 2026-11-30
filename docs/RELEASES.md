# Releases

Every push to `main` publishes a GitHub release tagged `v<versionCode>`, marked latest
([`.github/workflows/release.yml`](../.github/workflows/release.yml)):

- `rangemo-debug.apk`: the debug build (`app.rangemo.debug`, "Rangemo Debug"), the one to
  install from GitHub. It's a separate app from the Play one, so both can be installed.
- `rangemo-<versionCode>.aab`: the signed Google Play bundle (`app.rangemo`, without restaurant
  arrival), once release signing is set up (below), for uploading in Play Console. It can't be
  installed directly. The release build is published only through Play: Play App Signing
  re-signs it with Google's key, so an installable release APK signed with ours couldn't be
  updated from Play.

## Installing and updating the debug build

Debug builds check GitHub Releases on every app open and show a red dot on **⋮** (and beside
**Get latest version**) whenever a newer build is published. Tap **⋮ → Get latest version** in
Rangemo, or open
<https://github.com/mikelward/rangemo/releases/latest/download/rangemo-debug.apk>. The
browser downloads the APK; open it and allow installing from that source when Android asks.

Every debug build, from CI or a developer's machine, is signed with the same debug key,
committed as `app/debug.keystore` (Android's standard debug key, password `android`). So each
new debug APK installs over the last one and keeps your data. The key isn't a secret, and
nobody should treat a debug build as more than a family test build.

## Release signing (for Play)

The signed Play bundle needs four secrets in the repository's `production` environment. Until they exist, the workflow
publishes the debug APK only and leaves a notice saying so. Create the key once, on your own
computer, and keep the keystore file and passwords safe: losing them means the next release
can't install over the old one.

```sh
keytool -genkeypair -v -keystore rangemo-release.keystore -alias rangemo \
  -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 rangemo-release.keystore > rangemo-release.keystore.b64   # macOS: base64 -i rangemo-release.keystore
```

Then, in GitHub, create the environment once: the repository's Settings → Environments → New
environment, named `production`. Under **Deployment branches and tags**, choose **Selected
branches and tags** and add `main`, so only workflows running on `main` can read its secrets.
Add these under its **Environment secrets** (not as repository secrets, which every branch's
workflows can read):

| Secret | Value |
|---|---|
| `RELEASE_KEYSTORE_BASE64` | the contents of `rangemo-release.keystore.b64` |
| `RELEASE_KEYSTORE_PASSWORD` | the keystore password you chose |
| `RELEASE_KEY_ALIAS` | `rangemo` |
| `RELEASE_KEY_PASSWORD` | the key password (the same as the keystore password if you pressed Enter) |

Delete the `.b64` file afterwards. To publish without a new commit, run the **release**
workflow from the Actions tab.

## Building the signed Play bundle locally

```sh
RELEASE_KEYSTORE_FILE=$PWD/rangemo-release.keystore RELEASE_KEYSTORE_PASSWORD=... \
  RELEASE_KEY_ALIAS=rangemo RELEASE_KEY_PASSWORD=... ./gradlew :app:bundlePlay
```

It lands in `app/build/outputs/bundle/play/app-play.aab`. Upload it in Play Console and accept
Play App Signing (Google generates and keeps the app signing key; ours is only the upload key;
maintainer's decision, 2026-11-30).

## Publishing to Google Play internal testing

Once the app exists in Play Console and the first bundle has been uploaded manually (Google Play
requires one manual upload before its Publishing API works), `.github/workflows/release.yml` can
upload every push to `main` straight to the **Internal testing** track automatically:

1. In Google Cloud Console, enable the **Google Play Android Developer API** and create a service
   account with a JSON key.
2. In Play Console under **Users and permissions**, invite the service account email and grant
   **Releases → Release apps to testing tracks** for Rangemo (`app.rangemo`).
3. In GitHub under `https://github.com/mikelward/rangemo/settings/environments` → `production` →
   **Environment secrets**, add `PLAY_SERVICE_ACCOUNT_JSON` with the full contents of the JSON key
   file.

Until `PLAY_SERVICE_ACCOUNT_JSON` is set, the workflow still builds and attaches
`rangemo-<versionCode>.aab` to GitHub Releases and leaves a notice that the Play upload was
skipped.

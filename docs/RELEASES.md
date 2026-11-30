# Releases

Every push to `main` publishes a GitHub release tagged `v<versionCode>`, marked latest
([`.github/workflows/release.yml`](../.github/workflows/release.yml)):

- `rangemo-debug.apk`: the debug build (`app.rangemo.debug`, "Rangemo Debug"). Until Rangemo is
  on Google Play, this is the one to install.
- `rangemo.apk`: the signed release build (`app.rangemo`), once release signing is set up
  (below).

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

## Release signing (for later, and for Play)

The signed release APK needs four secrets in the repository's `production` environment. Until they exist, the workflow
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

## Building a signed APK locally

```sh
RELEASE_KEYSTORE_FILE=$PWD/rangemo-release.keystore RELEASE_KEYSTORE_PASSWORD=... \
  RELEASE_KEY_ALIAS=rangemo RELEASE_KEY_PASSWORD=... ./gradlew assembleRelease
```

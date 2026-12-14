# UTS VPN & SSH for Android

[**Download APKs**](https://github.com/jumormt/uts-vpn-android/releases/latest) · [中文使用指南](README.zh-CN.md) · [Build from source](#build-from-source) · [Licences](THIRD_PARTY.md)

Two independent Android apps for connecting to a campus network and working on your own servers. Both have English and Chinese interfaces. Install just the app you need.

| App | What it does | Requirements |
| --- | --- | --- |
| [UTS VPN Helper](https://github.com/jumormt/uts-vpn-android/releases/latest/download/UTS-VPN-Helper.apk) | Opens UTS web sign-in in F5 Access. Includes optional SSH and TCP port forwarding. | Android 10+ and a compatible version of F5 Access |
| [UTS SSH](https://github.com/jumormt/uts-vpn-android/releases/latest/download/UTS-SSH-arm64.apk) | Mobile SSH terminal powered by Ghostty VT, with SFTP transfers and document previews. | Android 10+, ARM64, an active VPN and your own SSH account |

**Check which VPN UTS assigned to you first.** The helper is for people authorised to use F5 at `vpn.uts.edu.au`. If UTS assigned you Akamai or `studyaccess.uts.edu.au`, use the [UTS VPN guide](https://www.uts.edu.au/for-students/current-students/managing-your-course/using-uts-systems/uts-vpn-guide). These apps are independent community projects, unaffiliated with UTS, F5 or Ghostty.

## Connect to UTS

1. Install [F5 Access from Google Play](https://play.google.com/store/apps/details?id=com.f5.edge.client_ics) and the signed helper APK from [Releases](https://github.com/jumormt/uts-vpn-android/releases/latest). If Android asks to allow installs from your browser, you can revoke that permission after installation.
2. Tap **Connect to UTS**. Check the gateway and sign-in domain in F5 Access, complete any required MFA and approve the Android VPN prompt. Stop if a certificate warning appears.
3. Check the gateway and connection status in F5 Access. The helper can detect a VPN on the default network, but it cannot identify the provider. **Disconnect F5** acts on the current F5 connection, including connections to other gateways.

If the shortcut fails, add `vpn.uts.edu.au` in F5 Access and enable **Web Logon**. The helper uses the [F5 Android URL interface](https://techdocs.f5.com/en-us/apm-f5-access/apm-f5-access-android-3-2-0/c_edge_client_chapter_title_addl_config_info.html). F5 handles the VPN tunnel and web sign-in. Android autofill depends on your password manager and the sign-in page. An existing sign-in session may skip the password screen.

## Open a terminal

1. Connect your VPN. UTS SSH requires a VPN on the app’s default network and works independently of the helper.
2. Tap **Add server**. Enter your SSH hostname, port and username. Compare the SHA-256 host fingerprint with a trusted copy from your administrator. Cancel if you cannot confirm it. The app blocks changed keys.
3. Tap the saved server to sign in. Use an SSH password for this connection, or register the **Phone public key** with your server administrator and choose **Use phone key**. Hold a disconnected card to edit or remove it.
4. Pinch to zoom, swipe to scroll, hold to select text and use **Tab** for remote completion. Tap **Servers** to switch between sessions.

The terminal supports ECDSA and RSA SHA-2 host signatures. It supports SSH password or public-key authentication. Keyboard-interactive challenges and Ed25519-only servers are currently unsupported. Changing VPN networks or Android reclaiming the app can disconnect open sessions.

### Browse files

Tap **Files** and enter an absolute path, `~/project` or a relative path. The browser has its own working directory and reuses your authenticated SSH connection. The server needs SFTP enabled.

- **Preview** UTF-8 text, log heads and tails, images, PDF pages, Office text and ZIP listings. Tap a PDF page number to jump. Pinch to zoom. PDF previews are limited to 80 MiB, Office and ZIP to 32 MiB and images to 12 MiB.
- **Upload** or **Save** individual files with the Android file picker. Existing remote files are protected. Servers advertising POSIX rename must support hard links for uploads. Interrupted transfers may leave a partial download or a hidden temporary upload.

### Optional port forwarding

In the helper, choose **SSH and port forwarding → Add rule**. Enter the host, local port and destination port. With SSH enabled, the destination is the server’s loopback interface. Register the helper’s separate public key before starting. Verify the server fingerprint independently on first use.

Direct mode opens a TCP connection to the specified host over the VPN. It adds no SSH encryption. Up to six rules can listen on `127.0.0.1`. Other apps on the device can reach these ports, so keep service authentication enabled. Forwarding stops when the VPN is lost or changes.

## Privacy and updates

- No preset SSH servers, personal credentials or forwarding rules. Server profiles and trusted host keys stay in app-private storage. The two apps use separate Android Keystore keys. Uninstalling or clearing app data removes those keys.
- The VPN helper does not receive your campus password, MFA codes or web session. UTS SSH uses an SSH password only for the current sign-in. Document previews may use temporary files in the app cache. Downloaded files remain where you save them.
- Compare downloaded APKs with [SHA256SUMS](https://github.com/jumormt/uts-vpn-android/releases/latest/download/SHA256SUMS). Use releases signed with the same key for upgrades. Local builds use your own signing keys.
- When reporting issues, leave out account details, private hosts, keys, sign-in links and session data.

## Build from source

Use JDK 21, Android SDK platform 36, Build Tools 36.0.0, NDK 28.2.13676358 and CMake 3.22.1. Set `ANDROID_HOME` to the SDK directory or configure `sdk.dir` in a local `local.properties` file.

```sh
./gradlew :app:assembleLocal :ssh:assembleLocal
./gradlew assembleRelease testReleaseUnitTest lintRelease
```

The first command creates non-debuggable APKs signed with your local Android development key in `app/build/outputs/apk/local/` and `ssh/build/outputs/apk/local/`. Release builds are unsigned. Tests run against local loopback SSH and SFTP fixtures with temporary keys. No UTS account is required to build or run them.

The native build downloads a pinned Tinyhack SSH archive and verifies the archive and precompiled Ghostty VT library. See [third-party notices](THIRD_PARTY.md) and [MIT licence](LICENSE).

# Third-party software

The original application code is distributed under the [MIT licence](LICENSE).
The organisations and projects mentioned here do not sponsor or endorse this project.

| Component | Use and licence |
| --- | --- |
| [JSch 2.28.9](https://github.com/mwiede/jsch) | SSH and SFTP in both apps. The [BSD notice and notices for bundled code](shared/assets/licenses/) ship in both APKs. |
| [Tinyhack SSH](https://github.com/yohanes/tinyhack-ssh/tree/821695ccd20c1f6dd6b72f695e09f87a5aec6680) | The ARM64 VT archive, headers and adapted JNI and gesture code come from this revision. [MIT notice](ssh/src/main/assets/licenses/tinyhack-ssh-MIT.txt). |
| [Ghostty](https://github.com/ghostty-org/ghostty) | Terminal emulation through the Ghostty VT library. [MIT notice](ssh/src/main/assets/licenses/ghostty-MIT.LICENSE). |
| Highway, simdutf, translate_c, uucode and Wuffs | [Bundled dependency notices](ssh/src/main/assets/licenses/) accompany the terminal APK. |
| [Gradle Wrapper 8.13](https://gradle.org/) | Build tooling. [Licence](gradle/wrapper/LICENSE) and [notices](gradle/wrapper/NOTICE). |
| [Apache MINA SSHD](https://mina.apache.org/sshd-project/) and [kXML](https://kxml.org/) | Test dependencies only. |

The [native build](ssh/src/main/cpp/CMakeLists.txt) checks SHA-256 digests for the download and the static library. It consumes a precompiled ARM64 library. Building this project does not rebuild the upstream Ghostty dependency from source. F5 Access is installed separately from Google Play.

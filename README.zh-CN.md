# UTS VPN 助手与 UTS SSH 安卓版

[下载最新版本](https://github.com/jumormt/uts-vpn-android/releases/latest) · [English](README.md) · [终端和文件预览手册](ssh/README.md) · [源码构建](README.md#build-from-source)

两个应用可以单独安装，界面支持中文和英文。项目由社区维护，与 UTS、F5 和 Ghostty 官方无隶属关系。

| 下载 | 功能 | 设备要求 |
| --- | --- | --- |
| [UTS VPN 助手](https://github.com/jumormt/uts-vpn-android/releases/latest/download/UTS-VPN-Helper.apk) | 打开 F5 网页登录，可选配置 SSH 或 TCP 端口转发 | Android 10 及以上，另需兼容的 F5 Access |
| [UTS SSH](https://github.com/jumormt/uts-vpn-android/releases/latest/download/UTS-SSH-arm64.apk) | 基于 Ghostty VT 的移动终端、SFTP 文件浏览、上传下载和文档预览 | Android 10 及以上的 ARM64 手机，已连接 VPN，拥有 SSH 账号 |

**先确认学校分配的 VPN 类型。** 助手仅适合已获准使用 `vpn.uts.edu.au` 的 F5 用户。使用 Akamai 或 `studyaccess.uts.edu.au` 的用户请走 [UTS 官方流程](https://www.uts.edu.au/for-students/current-students/managing-your-course/using-uts-systems/uts-vpn-guide)。

## 连接 UTS

1. 安装 [F5 Access](https://play.google.com/store/apps/details?id=com.f5.edge.client_ics) 和 VPN 助手。若手机要求临时允许浏览器安装应用，安装后可关闭该权限。
2. 点「连接 UTS」。在 F5 里核对网关和登录域名，完成学校要求的多因素验证并确认系统 VPN 请求。遇到证书警告请停止连接。
3. 在 F5 Access 确认连接状态。助手只识别当前默认网络是否为 VPN，其他 VPN 也可能触发提示。「断开 F5 连接」会影响当前 F5 网关。
4. 如果按钮无法调起登录，请在 F5 Access 中手动添加 `vpn.uts.edu.au` 并启用 Web Logon。登录和隧道由 F5 处理。助手不读取校园密码、验证码或登录会话。自动填充效果取决于手机密码管理器和网页，已有登录状态可能让密码框不再出现。

## 登录 SSH

1. 先连接 VPN，再打开 UTS SSH，点「添加服务器」。填写自己有权访问的服务器地址、端口和用户名。
2. 向管理员独立核对 SHA-256 主机指纹，确认一致后保存。主机密钥变化会阻止登录。
3. 点卡片使用 SSH 密码登录，或按管理员的流程登记「手机登录公钥」并选择「用手机密钥」。长按已关闭会话的卡片可修改配置。支持 ECDSA 和 RSA SHA-2 主机签名，暂不支持仅提供 Ed25519 的服务器或交互式二次验证。
4. 点「文件」直接输入路径，预览 PDF、图片、Office 文字和压缩包清单。文件浏览器复用现有 SSH 会话，服务器需允许 SFTP。详见[操作手册](ssh/README.md)。

## 端口转发

在助手内打开「SSH 与端口转发 → 添加规则」，填写服务器及端口。SSH 模式需要登记助手自己的公钥，首次使用时独立核对主机指纹。直连模式依赖 VPN 和目标服务本身的加密。最多启用 6 条规则，仅监听本机 `127.0.0.1`，手机上其他应用也可访问，请保留服务自身的身份验证。VPN 切换或断开后需要重新启动转发。

## 安装与隐私

- 可从发布页下载 [SHA256SUMS](https://github.com/jumormt/uts-vpn-android/releases/latest/download/SHA256SUMS) 校验安装包。升级请使用同一签名的版本。
- 初次安装没有预设 SSH 服务器和转发规则。两个应用各自使用 Android Keystore，卸载或清除应用数据会删除相应密钥。SSH 密码只用于当次登录。
- 提交反馈时请去掉个人账号、服务器信息、密钥、登录链接和会话数据。
- 代码采用 [MIT 许可证](LICENSE)，第三方组件见[依赖及许可](THIRD_PARTY.md)。

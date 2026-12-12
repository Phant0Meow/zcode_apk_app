# zcode_apk_app

把 [ZCode](https://zcode.z.ai) 的网页版装进一个安卓 App 里的小壳子（WebView 外壳）。
纯 Android 框架实现，**没有任何第三方依赖**，安装包只有 100 KB 出头。

- 安装包：[ZCode-1.0.0.apk](./ZCode-1.0.0.apk)
- 包名 `in.meow.zcode`，版本 1.0.0，minSdk 24（Android 7.0+）
- 使用说明：[使用说明.md](./使用说明.md)

> 这个项目跟 Z.ai / ZCode 官方无关，图标和名称属于它们，仅作个人使用。

## 它解决什么问题

ZCode 的网页版是给桌面浏览器设计的。这个壳把它装进手机：

- **专属链接本机保存**：第一次打开粘贴 ZCode 给你的链接，之后点图标直接进（链接不写进安装包、不上传）。
- **桌面长按菜单改链接**：ZCode 官方可能定期换链接，长按图标 →「修改链接」，这是唯一的入口。
- **下载**：网页里的下载（包括「点完立刻作废 blob 地址」的写法）都能存进手机「下载」目录，连续多个下载会排队。
- **上传**：系统的文件选择器 / 相册，不需要存储权限。
- **语音输入**：网页要麦克风时弹系统授权。
- **新窗口**：站内新窗口留在 App 内；站外链接交给系统浏览器。
- **登录跳转留在 App 内**：ZCode 登录会整页跳到 z.ai / 智谱的登录页，壳让它留在 App 里完成，登录状态存在 App 自己的网页存储里。
- **断线自动重连**：断网 / 5xx / 超时自动重试；链接失效（404/401）提示去桌面长按改链接。
- **深浅色跟随、折叠屏/旋转不重载、键盘不遮挡**。

## 安装

1. 下载 [ZCode-1.0.0.apk](./ZCode-1.0.0.apk)，传到手机。
2. 点开安装（允许「未知来源」）。
3. 第一次打开，粘贴你自己的 ZCode 链接。

APK 里**不含任何人的链接或账号**；每个人装上后填自己的链接，数据只存在本机。

## 使用要点

- 第一次需要在 App 里登录一次（China 手机号/密码，或 Global 邮箱）。登录状态之后会保留。
- **「Continue with Google」在 App 内嵌网页里会被 Google 拒绝**，这是 Google 的限制，请用邮箱/手机号登录。
- 换链接：桌面长按图标 →「修改链接」。个别桌面不显示应用快捷方式时，清除 App 数据会回到首次粘贴界面。

## 构建

需要 JDK 17、Android SDK 35、Gradle 8.9（或直接用自带的 Gradle Wrapper）。

```bash
cd ZCode
# 自己生成一把签名钥匙（仓库里不包含任何人的钥匙）
keytool -genkeypair -keystore keystore/zcode-debug.keystore -alias zcode \
        -storepass android -keypass android -keyalg RSA -keysize 2048 \
        -validity 36500 -dname "CN=ZCode, OU=Meow, O=Meow, L=Home, C=CN"
gradle assembleRelease        # 或 ./gradlew assembleRelease
```

Windows 上也可以直接双击根目录的 `build.cmd`（会优先使用同级的工具链目录，其次本目录的 `.toolchain`）。

- 版本号在 `ZCode/app/build.gradle` 里改。
- 排查网页问题时可以打一个开了 WebView 远程调试的包：`gradle assembleRelease -PwebDebug=true`。
  默认关闭，正式包在反编译后连 `setWebContentsDebuggingEnabled` 的调用都不存在。

## 隐私

- 源码和 APK 里没有域名以外的任何地址，没有任何人的链接、账号、IP。
- App 不包含统计/上报代码，除了加载你填的链接本身，不向任何服务器发送东西。
- 链接存在 App 私有数据里，卸载即消失；WebView 的 cookie 也只在本地。
- 仓库**不包含**签名钥匙（`ZCode/keystore/` 已被忽略）。钥匙只影响「谁能给你的手机推升级包」，与 APK 分发无关。

## 许可

代码以 [MIT](./LICENSE) 许可发布。ZCode / Z.ai 的名称和图标归其所有者，本项目与官方无关。

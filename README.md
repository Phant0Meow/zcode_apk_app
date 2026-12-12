# zcode_apk_app

**下载安装包直接用，不需要源码，不需要构建。**

## ⬇ [点这里下载最新版 APK](https://github.com/Phant0Meow/zcode_apk_app/releases/latest)

当前版本 **1.0.0**，约 105 KB，Android 7.0 及以上。
每个版本的安装包都放在 [Releases](https://github.com/Phant0Meow/zcode_apk_app/releases) 里；
仓库根目录的 `ZCode-1.0.0.apk` 是同一文件的存档，下载二选一即可。

---

## 三步用起来

1. **安装**：下载上面的 APK，传到手机，点开安装（系统提示「未知来源」时允许一次即可）。
2. **第一次打开**：把 ZCode 给你的专属链接粘贴进去，点「保存并打开」。
3. **以后**：点桌面上的 ZCode 图标直接进，不用再输任何东西。

**换链接**：回到桌面，**长按 ZCode 图标 → 修改链接**（这是唯一入口，App 页面里没有这个按钮）。

第一次使用需要在 App 里登录一次 ZCode（China 手机号/密码，或 Global 邮箱），之后登录状态会保留。
**「Continue with Google」在 App 内嵌网页里会被 Google 拒绝**，这是 Google 的限制，请走邮箱或手机号。

更详细的使用说明见 [使用说明.md](./使用说明.md)。

---

## 这个壳做了什么

ZCode 的网页版是给桌面浏览器设计的，这个 App 把它装进手机，并补上手机上的体验：

- **专属链接本机保存**：第一次粘贴，之后直接进；链接不写进安装包、不上传。
- **桌面长按改链接**：ZCode 官方可能定期更换链接，长按图标即可换。
- **下载**：网页里的下载（包括「点完立刻作废 blob 地址」的写法）保存到手机「下载」目录，连续多个下载会排队。
- **上传**：系统的文件选择器 / 相册，不需要存储权限。
- **语音输入**：网页要麦克风时弹系统授权。
- **新窗口**：站内新窗口留在 App 内；站外链接交给系统浏览器。
- **登录跳转留在 App 内**：ZCode 登录会整页跳到 z.ai / 智谱的登录页，壳让它留在 App 里完成。
- **断线自动重连**：断网 / 5xx / 超时自动重试；链接失效（404/401）提示去桌面长按改链接。
- **深浅色跟随、折叠屏/旋转不重载、键盘不遮挡**。

## 隐私

- APK 内**不含任何人的链接或账号**；每个人装上后填自己的链接，数据只存在本机（卸载即消失）。
- 没有统计/上报代码，除了加载你填的链接本身，不向任何服务器发送东西。
- 仓库不包含任何签名钥匙（`ZCode/keystore/` 已被忽略）。

## 自己构建（可选，普通用户不需要）

需要 JDK 17、Android SDK 35、Gradle 8.9（或直接用自带的 Gradle Wrapper）。

```bash
cd ZCode
# 自己生成一把签名钥匙（仓库里不包含任何人的钥匙）
keytool -genkeypair -keystore keystore/zcode-debug.keystore -alias zcode \
        -storepass android -keypass android -keyalg RSA -keysize 2048 \
        -validity 36500 -dname "CN=ZCode, OU=Meow, O=Meow, L=Home, C=CN"
gradle assembleRelease        # 或 ./gradlew assembleRelease
```

Windows 上也可以直接双击根目录的 `build.cmd`。

- 版本号在 `ZCode/app/build.gradle` 里改。
- 排查网页问题时可以打一个开了 WebView 远程调试的包：`gradle assembleRelease -PwebDebug=true`。
  默认关闭，正式包反编译后连 `setWebContentsDebuggingEnabled` 的调用都不存在。

## 许可证

代码以 [MIT](./LICENSE) 许可发布。ZCode / Z.ai 的名称和图标归其所有者，本项目与官方无关。

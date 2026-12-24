# 地摊 · Ditan

一个用 Kotlin 和 Jetpack Compose 编写的 Android 原生角色聊天应用。导入角色卡，选择预设，连接自己的模型服务就能开始纯文字对话。无需在手机或电脑上另外启动酒馆服务器。

**[下载 Android 正式版](https://github.com/zhzipu/Ditan/releases/latest)** · [更新记录](https://github.com/zhzipu/Ditan/releases) · [反馈问题](https://github.com/zhzipu/Ditan/issues)

<p>
  <img src="docs/screens/home.png" width="31%" alt="地摊的角色列表">
  <img src="docs/screens/chat-colors.png" width="31%" alt="带引号着色、动作和引用块的聊天">
  <img src="docs/screens/world-global.png" width="31%" alt="全局和独立世界书">
</p>

截图由 Robolectric 使用示例角色和模拟回复生成。

## 开始聊天

1. 在 Android 8.0 或更高版本的设备上安装发布页中的 APK。可用同页的 `.sha256` 文件核对下载内容。
2. 在首页右上角打开模型设置，填写兼容 OpenAI 的 HTTPS 地址、模型名和密钥。选择「对话补全」或「文本补全」。本应用不附带模型或服务账号。
3. 打开示例角色「南枝」，或者从右上角的加号导入 PNG、JSON 角色卡。输入一句带「灯塔」的话，通过聊天菜单中的「提示词预览」查看世界书如何参与对话。
4. 从输入框左侧的箭头打开「对话补全预设」，导入自己的 JSON 文件。也可以使用内置的「默认预设」。从「预设设置」调整当前预设的条目。

## 聊天与扩展

| 功能 | 使用方式 |
| --- | --- |
| 聊天 | 流式生成、继续写、重新生成、切换候选、创建分支、导入和导出 JSONL。重新生成会排除当前回复及其候选。删除某条消息时，会一并删除此后的消息。 |
| 文字样式 | 成对星号加粗，六种双引号着色，支持斜体、下划线、删除线、引用块和代码。编辑和请求模型时保留原文。 |
| 角色卡 | 读取头像、开场白、角色设定、随卡正则和世界书。没有头像时显示首字。 |
| 世界书 | 全局世界书适用于开启扫描的角色。独立世界书可绑定角色、对话或人设。可设置关键词、扫描深度、插入位置和预算，查看命中条目。 |
| 预设与正则 | 编辑提示词顺序、采样参数、上下文长度和提示词后处理。读取预设内的正则，可单独测试替换效果。 |
| 酒馆助手 | 通过 QuickJS 运行部分事件、按钮和变量脚本。常规设置使用原生界面，需要 HTML 的预设面板可在应用内的 WebView 打开。 |

## 兼容性与数据

- 参考 [SillyTavern](https://github.com/SillyTavern/SillyTavern) 的文件格式和提示词处理方式独立开发。支持部分酒馆助手接口。依赖完整浏览器环境、远程脚本或服务器插件的预设可能无法运行。聊天正文不渲染交互式 HTML 角色卡。
- 公开版使用项目自带的基础预设。第三方预设需自行导入。仅启用可信来源的脚本，脚本可能读取或修改当前会话。
- 角色、预设和聊天保存在应用私有目录。密钥由 Android Keystore 保护，聊天文本没有单独加密。发送消息时，相关对话、角色设定和命中的世界书内容会发往你配置的模型服务。
- 正式版包名为 `dev.tavern.nativechat.release`，与开发版 `dev.tavern.nativechat` 分开存储。卸载会清除对应应用的本地数据，换版本前请先导出需要保留的内容。

## 从源码构建

准备 JDK 17、Android SDK 37、NDK 26.1.10909125、CMake 3.22.1 和 Node.js 22。配置 `ANDROID_HOME` 或在本地 `local.properties` 中设置 `sdk.dir`。Windows 请把下方的 `./gradlew` 换为 `.\gradlew.bat`。

```sh
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest :app:lintDebug
node --test tests/engine.mjs
./gradlew :app:assembleRelease
```

调试 APK 在 `app/build/outputs/apk/debug/`。Release 任务在 `app/build/outputs/apk/release/` 生成未签名的 APK，分发前需使用自己的密钥签名。仓库不包含发布密钥。两项依赖本地第三方预设的可选测试在没有样本时跳过。

## 许可

地摊以 [GNU AGPL v3.0](LICENSE) 开源。第三方组件保留原许可，详见[组件声明](app/src/main/assets/licenses/NOTICE.txt)和 [QuickJS-NG 许可](app/src/main/cpp/qjs/LICENSE)。

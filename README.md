# Go Commit AI

Go Commit AI 是一个轻量 IntelliJ IDEA 插件，只根据 Commit 面板中勾选的变更生成提交信息。

![Go Commit AI Logo](marketplace/logo-128.png)

## 特性

- 只读取和发送当前勾选的变更，不扫描整个项目
- 单次调用 OpenAI Compatible `/chat/completions` 接口
- 支持复用本机 Codex CLI 当前登录，无需另外填写 API Key
- 从兼容接口的 `/models` 获取模型并下拉选择
- 点击后先显示“正在生成中...”，收到内容后流式写入提交框
- API Key 通过 JetBrains PasswordSafe 保存
- Diff 和输出 Token 均有硬上限
- 不包含遥测，不经过插件作者服务器
- 生成结果只填入提交框，不会自动提交

## 安装

1. 打开 IDEA 的 `Settings | Plugins`。
2. 点击齿轮按钮，选择 `Install Plugin from Disk...`。
3. 选择构建产物 `go-commit-ai-0.4.2.zip`。
4. 重启 IDEA。

## 配置

打开 `Settings | Tools | Go Commit AI`，选择一种模型提供方。

### Codex CLI（复用当前登录）

1. 安装 Codex CLI，并在终端执行 `codex login`。
2. 在设置中选择 `Codex CLI（复用当前登录）`。
3. 点击“检测 Codex”，确认 CLI 和登录状态正常。
4. 模型留空时跟随 Codex 默认模型，也可以填写指定模型。

插件会自动尝试常见的 Homebrew、NVM、Volta 和 Windows npm 安装位置。如果仍无法找到 `codex`，macOS/Linux 请执行 `which codex`，Windows 请执行 `where codex`，将返回的完整路径填写到“Codex 命令”。

插件不会读取或复制 Codex 登录凭据。生成时通过官方 `codex exec` 复用当前登录，在独立临时目录中以只读、无会话持久化方式运行，并且只通过标准输入提供生成规则和所选 diff。Codex CLI 当前按事件返回最终消息，插件会以打字效果将结果写入提交框。

使用 ChatGPT 登录 Codex 时会占用相应套餐中的 Codex 使用额度；使用 API Key 登录 Codex 时由对应 API 账户计费。

### OpenAI Compatible API

填写：

- 接口地址：OpenAI Compatible API 的 Base URL 或完整 `/chat/completions` 地址
- API Key
- 模型名称
- 生成规则
- Diff、输出 Token 和超时上限

配置完成后，在 Commit 面板勾选需要提交的文件，点击闪电图标即可生成提交信息。

DeepSeek V4 默认会开启思考模式，较小的输出 Token 上限可能全部被推理内容占用。插件会对 `deepseek-v4-*` 自动关闭思考模式，以减少等待和 Token 消耗。

## 隐私

插件只在用户点击生成按钮时，将当前勾选的 diff 和生成规则发送到用户选择的模型服务。OpenAI Compatible 模式直接请求用户配置的地址；Codex CLI 模式调用本机 `codex exec` 并复用其登录状态。请求不会经过插件作者的服务器，插件不读取 Codex 凭据、不包含遥测，也不会自动提交代码。模型服务如何处理请求数据取决于用户与该服务商之间的协议，发送前请确认 diff 中不含不应外发的信息。

## 本地构建

需要 Java 21 和 IntelliJ IDEA 2024.2 或更高版本：

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew clean test buildPlugin
```

如果 IDEA 不在默认的 `/Applications/IntelliJ IDEA.app`：

```bash
JAVA_HOME=/path/to/jdk21 ./gradlew clean test buildPlugin -PlocalIdePath="/path/to/IntelliJ IDEA.app"
```

## 发布

首次发布需要在 JetBrains Marketplace 网页手动上传 `build/distributions` 中的 ZIP。首次发布通过后，可配置以下环境变量并运行 `publishPlugin`：

```bash
export PUBLISH_TOKEN='Marketplace token'
export CERTIFICATE_CHAIN='PEM certificate chain'
export PRIVATE_KEY='PEM private key'
export PRIVATE_KEY_PASSWORD='private key password'
JAVA_HOME=$(/usr/libexec/java_home -v 21) ./gradlew publishPlugin
```

## 许可证

本项目使用 [MIT License](LICENSE)。

源码仓库：[LuisFaye/go-commit-ai](https://github.com/LuisFaye/go-commit-ai)

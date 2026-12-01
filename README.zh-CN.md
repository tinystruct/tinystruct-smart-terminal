<div align="center">

# SmartTerminal — 自然语言操作系统代理

**通过自然语言与 MCP Shell 工具操作你的电脑，基于 [tinystruct](https://github.com/tinystruct/tinystruct) 框架构建。**

[![Java](https://img.shields.io/badge/Java-17%2B-orange?logo=openjdk)](https://openjdk.org/)
[![tinystruct](https://img.shields.io/badge/tinystruct-1.7.40-blue)](https://github.com/tinystruct/tinystruct)
[![MCP](https://img.shields.io/badge/Protocol-MCP-purple)](https://modelcontextprotocol.io/)
[![License](https://img.shields.io/badge/License-Apache%202.0-green)](LICENSE)

[English](README.md) | **简体中文** | [日本語](README.ja.md) | [한국어](README.ko.md) | [Español](README.es.md) | [Français](README.fr.md) | [Deutsch](README.de.md)

![SmartTerminal Banner](static/banner.png)

</div>

---

**SmartTerminal** 是一款基于 [tinystruct](https://github.com/tinystruct/tinystruct) Java 框架（`1.7.40`）构建的 AI 终端代理，灵感源自 [SmartDBA](https://github.com/tinystruct/tinystruct-smart-dba)。你可以直接用自然语言向电脑下达任务——例如*“查看内存占用最高的前 5 个进程”*、*“查找所有大于 10MB 的 `.log` 文件”* 或 *“检查 git 状态和最近的提交记录”*。SmartTerminal 会将你的请求转换为适配当前操作系统的 Shell 命令，通过 [Model Context Protocol (MCP)](https://modelcontextprotocol.io/) 终端工具执行，并以带 ANSI 色彩的 Markdown 格式实时流式输出到终端。

---

## 目录

- [核心特性](#核心特性)
- [工作原理](#工作原理)
- [安全模型](#安全模型)
- [环境要求](#环境要求)
- [快速开始](#快速开始)
- [使用方式](#使用方式)
- [配置说明](#配置说明)
- [MCP 暴露的工具](#mcp-暴露的工具)
- [项目结构](#项目结构)
- [运行测试](#运行测试)
- [开源协议](#开源协议)

---

## 核心特性

- **流式交互式 CLI**：逐块实时渲染模型响应为带 ANSI 色彩的 Markdown（标题、列表、语法高亮代码块与表格），同时自动隐藏内部 JSON 工具调用块。
- **跨平台 MCP Shell 执行**：在 Windows 上自动使用 PowerShell（`powershell.exe`，全链路 UTF-8 输出），在 Linux/macOS 上使用 `/bin/bash`（或 `/bin/sh`）；支持自定义 Shell 路径和单条命令超时时间（默认 `30s`，最高 `300s`）。
- **有状态的会话工作目录**：通过 `terminal/cd` 和 `terminal/cwd` 在多轮对话中持续跟踪工作目录变更。
- **灵活的大模型支持**：默认接入 Google Gemini（`gemini-3.5-flash-lite`），同时支持通过 `agent.api_url` 连接任意 OpenAI 兼容 API。
- **CLI 与 HTTP + SSE 双模式**：既可在终端中进行交互或单次提问，也可通过 HTTP 暴露 `chat` 接口，并借助 Server-Sent Events（SSE）实时推送 Token 流。
- **对话记忆与自定义技能**：多轮对话历史持久化保存在 `.agent_history.json` 中，并支持通过 `agent.skill_file` 加载可选的 Markdown 技能文件，为模型注入领域专家指引。
- **纵深防御安全机制**：结合确定性只读命令分类器、高危命令警告、交互式 `[y/N]` 确认、可选的 TypeSafe JEV 语义审查以及工作区隔离的文件操作保护。

---

## 工作原理

```mermaid
flowchart LR
    User["用户 (CLI / HTTP + SSE)"] --> Agent["SmartTerminal 代理\n(LLM 流式输出 + Markdown 渲染)"]
    Agent --> Gate{"安全闸门\n(只读分类器 +\n可选 TypeSafe JEV)"}
    Gate -- "只读命令" --> MCP["SmartTerminalServer\n(MCP 服务器)"]
    Gate -- "变更 / 高危命令" --> Prompt["交互式 [y/N] 确认"]
    Prompt -- "用户批准" --> MCP
    MCP --> Tool["TerminalTool\n(PowerShell / Bash)"]
    Tool --> OS["操作系统"]
```

---

## 安全模型

模型输出始终被视为不可信输入。SmartTerminal 内置多层独立安全防护：

| 防护层 | 安全机制 |
|---|---|
| **确定性只读基线** | 仅当命令被严格判定为只读时（`TerminalTool.isReadOnlyCommand`），`terminal/execute` 才会免确认执行。凡是包含命令链接（`;`、`&&`、`\|\|`、`&`）、重定向（`>`、`<`）、子 Shell（`$(...)`、反引号）、脚本块（`{ ... }`）、多行脚本或任何变更类命令，均自动触发 `[y/N]` 确认。 |
| **高危命令警告** | 遇到破坏性模式（如 `rm -rf`、`Remove-Item -Recurse -Force`、`del /s`、`shutdown`、`format`、`sudo`、`curl \| sh`）时，系统会在请求确认前显示醒目的红色加粗 **`[HIGH RISK COMMAND]`** 警告。 |
| **TypeSafe JEV 语义审查** | 配置 `TYPESAFE_API_KEY` 后，TypeSafe JEV 模型会在执行前对只读命令进行额外的语义安全审查。你也可以将 `terminal/execute` 加入 `typesafe.routing.confirm-actions`，强制*每一条*命令都需人工确认。 |
| **无审批人则禁止副作用** | 在非交互式环境中（如单次 `--message` 模式或 HTTP `chat` 接口），由于没有人工审批通道，所有状态变更类 Shell 命令与文件写入操作均会被拒绝。 |
| **工作区隔离的文件操作** | 代理的 `read` 和 `write` 操作严格限制在 `agent.workspace`（默认当前工作目录）内，拦截对 `application.properties`、`.agent_history.json` 的访问，以及 `..` 路径穿越和逃逸出根目录的符号链接。 |

---

## 环境要求

- **Java 17** 或更高版本
- **Maven 3.6+**（或直接使用项目自带的 `./mvnw` / `mvnw.cmd`）
- **Google Gemini** API 密钥（或任意 **OpenAI 兼容** API 密钥与接口地址）

---

## 快速开始

### 1. 克隆并构建

```bash
git clone https://github.com/tinystruct/tinystruct-smart-terminal.git
cd tinystruct-smart-terminal
./mvnw package          # 编译、运行测试并将依赖复制到 lib/
```

*（在 Windows PowerShell 中请使用 `.\mvnw.cmd package`。）*

### 2. 配置 API 密钥并启动

**Windows（PowerShell）：**

```powershell
$env:GEMINI_API_KEY = "your-api-key"
.\bin\dispatcher.cmd chat
```

**Linux / macOS：**

```bash
export GEMINI_API_KEY="your-api-key"
bin/dispatcher chat
```

### 3. 试试这些指令

- `我当前使用的是什么操作系统和 Shell，当前目录下有哪些文件？`
- `显示内存占用最高的前 5 个进程`
- `查找当前文件夹中所有大于 10MB 的 .log 文件`
- `创建一个名为 demo 的文件夹，并在里面放一个 hello.txt 文件` *（会提示 `[y/N]` 确认）*

---

## 使用方式

### 交互式 CLI 会话

```bash
bin/dispatcher chat        # Linux / macOS
bin\dispatcher.cmd chat    # Windows
```

内置会话命令：
- `clear` — 清空对话历史（`.agent_history.json`）。
- `exit` 或 `quit` — 退出会话。

### 单次消息模式（One-Shot）

```bash
bin/dispatcher chat --message "列出当前目录下的所有文件"
```

打印格式化结果后立即退出。由于单次模式无法弹出交互式确认，仅允许执行只读命令。

### HTTP + SSE 模式

使用 tinystruct 内置 HTTP 服务器对外提供服务：

```bash
bin/dispatcher start --import org.tinystruct.system.HttpServer --import org.tinystruct.app.SmartTerminal
```

通过 HTTP 调用 `chat` 接口（`?q=chat&message=...`）：实时生成的 Token 增量会通过 Server-Sent Events（SSE）推送，最终响应返回原始 Markdown。与单次模式相同，无人工审批通道时会拒绝状态变更命令。

### 独立 MCP 服务器模式

仅启动 MCP 终端服务器，供外部 MCP 客户端连接调用：

```bash
bin/dispatcher start --import org.tinystruct.system.HttpServer --import org.tinystruct.app.SmartTerminalServer
```

---

## 配置说明

所有配置位于 [`src/main/resources/application.properties`](src/main/resources/application.properties)。格式为 `$_NAME` 的配置项会自动读取对应的环境变量 `NAME`。

```properties
# LLM
agent.api_key=$_GEMINI_API_KEY
agent.model=gemini-3.5-flash-lite
# agent.api_url=...                   # OpenAI 兼容接口地址；默认使用 Gemini
# agent.workspace=.                   # read/write 文件操作的根目录限制
# agent.skill_file=path/to/SKILL.md   # 可选：附加到系统提示词的 Markdown 技能文件

# 终端执行设置
terminal.shell=                       # 可选：覆盖默认 Shell（如 pwsh、/bin/zsh）
terminal.timeout.seconds=30           # 默认命令超时秒数（最高 300）

# 内部 MCP 服务器（生产环境请修改 Token）
mcp.server.url=http://localhost:8080/
mcp.auth.token=123456

# 审批规则（TypeSafe / JEV）
typesafe.routing.confirm-actions=     # 添加 terminal/execute 可要求确认每一条命令
typesafe.api-key=$_TYPESAFE_API_KEY   # 可选：为只读命令启用语义审查
```

| 配置项 | 默认值 | 说明 |
|---|---|---|
| `agent.api_key` | `$_GEMINI_API_KEY` | Gemini 或 OpenAI 兼容服务商的 API 密钥。 |
| `agent.model` | `gemini-3.5-flash-lite` | 发送给 LLM API 的模型名称。 |
| `agent.api_url` | *（空 — Gemini）* | 自定义 OpenAI 兼容的 Chat Completions 接口 URL。 |
| `agent.workspace` | `.` | 限制 `read` 与 `write` 文件操作的工作区根目录。 |
| `agent.skill_file` | *（空）* | 注入到系统提示词中的 Markdown 文件路径。 |
| `terminal.shell` | *（系统默认）* | 自定义 Shell 可执行程序（如 `pwsh`、`/bin/zsh`、`cmd.exe`）。 |
| `terminal.timeout.seconds` | `30` | 单条命令默认超时时间（秒，上限 `300`）。 |
| `mcp.server.url` | `http://localhost:8080/` | 内嵌或远程 MCP 服务器地址。 |
| `mcp.auth.token` | `123456` | MCP 认证 Bearer Token（**生产环境请务必修改**）。 |
| `typesafe.api-key` | `$_TYPESAFE_API_KEY` | 可选的 TypeSafe JEV API 密钥，用于命令语义审查。 |
| `typesafe.routing.confirm-actions` | *（空）* | 逗号分隔的强制确认操作列表（如 `terminal/execute`）。 |

---

## MCP 暴露的工具

| 工具名称 | 参数 | 功能说明 |
|---|---|---|
| `terminal/info` | *（无）* | 返回操作系统、架构、主机名、当前用户、默认 Shell 及当前工作目录。 |
| `terminal/cwd` | *（无）* | 获取当前会话的工作目录。 |
| `terminal/cd` | `path` *（必填）* | 切换当前会话的工作目录。 |
| `terminal/execute` | `command` *（必填）*, `cwd`, `timeout` | 执行 Shell 命令，支持可选工作目录与超时时间（默认 `30s`，最高 `300s`）。 |

---

## 项目结构

```text
tinystruct-smart-terminal/
├── src/main/java/org/tinystruct/app/
│   ├── SmartTerminal.java            # 交互式 CLI、HTTP/SSE 代理、LLM 流式渲染与安全审批闸门
│   ├── SmartTerminalServer.java      # 注册终端工具的 MCP 服务器
│   └── tools/
│       └── TerminalTool.java         # MCP Shell 工具、跨平台执行器、只读与高危分类器
├── src/main/resources/
│   └── application.properties        # 代理、终端、MCP 及 TypeSafe 配置文件
├── src/test/java/org/tinystruct/app/
│   ├── CompletionTest.java           # 补全测试
│   ├── StreamRendererTest.java       # 流式 Markdown 渲染与工具调用块隐藏测试
│   └── tools/
│       └── TerminalToolSafetyTest.java  # 只读与高危命令分类器测试
└── static/
    └── banner.png                    # 项目横幅图
```

---

## 运行测试

使用 Maven 运行 JUnit 5 测试套件：

```bash
./mvnw test       # Linux / macOS
.\mvnw.cmd test   # Windows
```

---

## 开源协议

基于 **Apache License 2.0** 协议开源，详见 [LICENSE](LICENSE)。

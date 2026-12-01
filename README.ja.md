<div align="center">

# SmartTerminal — 自然言語 OS エージェント

**[tinystruct](https://github.com/tinystruct/tinystruct) 上に構築された、MCP シェルツール経由で自然言語からコンピュータを操作できる AI ターミナルエージェント。**

[![Java](https://img.shields.io/badge/Java-17%2B-orange?logo=openjdk)](https://openjdk.org/)
[![tinystruct](https://img.shields.io/badge/tinystruct-1.7.40-blue)](https://github.com/tinystruct/tinystruct)
[![MCP](https://img.shields.io/badge/Protocol-MCP-purple)](https://modelcontextprotocol.io/)
[![License](https://img.shields.io/badge/License-Apache%202.0-green)](LICENSE)

[English](README.md) | [简体中文](README.zh-CN.md) | **日本語** | [한국어](README.ko.md) | [Español](README.es.md) | [Français](README.fr.md) | [Deutsch](README.de.md)

![SmartTerminal Banner](static/banner.png)

</div>

---

**SmartTerminal** は、[tinystruct](https://github.com/tinystruct/tinystruct) Java フレームワーク（`1.7.40`）上に構築された AI ターミナルエージェントで、[SmartDBA](https://github.com/tinystruct/tinystruct-smart-dba) をモデルに設計されています。*「メモリ使用量上位 5 件のプロセスを表示して」*、*「10MB より大きい `.log` ファイルをすべて探して」*、*「git status と最近のコミットを確認して」* のように自然言語で依頼するだけで、OS に適したシェルコマンドへ変換し、[Model Context Protocol (MCP)](https://modelcontextprotocol.io/) ターミナルツールを通じて実行、結果を ANSI カラー付き Markdown としてターミナルにリアルタイムストリーミング表示します。

---

## 目次

- [主な機能](#主な機能)
- [アーキテクチャ](#アーキテクチャ)
- [安全性モデル](#安全性モデル)
- [前提条件](#前提条件)
- [クイックスタート](#クイックスタート)
- [使い方](#使い方)
- [設定](#設定)
- [MCP で公開されるツール](#mcp-で公開されるツール)
- [プロジェクト構成](#プロジェクト構成)
- [テスト](#テスト)
- [ライセンス](#ライセンス)

---

## 主な機能

- **ストリーミング対話型 CLI**：モデルの応答をチャンク単位でリアルタイムに ANSI カラー付き Markdown（見出し、リスト、シンタックスハイライト付きコードブロック、テーブル）として描画し、内部の JSON ツール呼び出しブロックは非表示にします。
- **MCP 経由のクロスプラットフォーム実行**：Windows では PowerShell（UTF-8 出力の `powershell.exe`）、Linux/macOS では `/bin/bash`（または `/bin/sh`）を自動選択。シェルの上書きやコマンド単位のタイムアウト設定（デフォルト `30s`、最大 `300s`）にも対応します。
- **ステートフルな作業ディレクトリ管理**：`terminal/cd` と `terminal/cwd` により、ターンをまたいでセッションの作業ディレクトリを追跡します。
- **柔軟な LLM 対応**：デフォルトで Google Gemini（`gemini-3.5-flash-lite`）を使用し、`agent.api_url` により任意の OpenAI 互換 API エンドポイントも利用可能です。
- **CLI と HTTP + SSE のデュアルモード**：ターミナルでの対話・ワンショット実行に加え、HTTP 経由で `chat` アクションを公開し、Server-Sent Events（SSE）でトークンをライブ配信できます。
- **会話メモリとカスタムスキル**：会話履歴を `.agent_history.json` に永続化し、任意の Markdown スキルファイル（`agent.skill_file`）でシステムプロンプトに専門知識を追加できます。
- **多層防御の安全性**：決定論的な読み取り専用コマンド判定、高リスク警告、対話的な `[y/N]` 承認、オプションの TypeSafe JEV 意味審査、ワークスペース制限付きファイル操作を組み合わせています。

---

## アーキテクチャ

```mermaid
flowchart LR
    User["ユーザー (CLI / HTTP + SSE)"] --> Agent["SmartTerminal エージェント\n(LLM ストリーミング + Markdown 描画)"]
    Agent --> Gate{"安全ゲート\n(読み取り専用分類器 +\n任意 TypeSafe JEV)"}
    Gate -- "読み取り専用" --> MCP["SmartTerminalServer\n(MCP サーバー)"]
    Gate -- "変更 / 高リスク" --> Prompt["対話的 [y/N] 承認"]
    Prompt -- "承認済み" --> MCP
    MCP --> Tool["TerminalTool\n(PowerShell / Bash)"]
    Tool --> OS["オペレーティングシステム"]
```

---

## 安全性モデル

モデルの出力は常に信頼できない入力として扱われます。SmartTerminal は複数の独立した安全策を強制します：

| レイヤー | 保護内容 |
|---|---|
| **決定論的な読み取り専用基準** | `terminal/execute` は、コマンドが確実に読み取り専用であると判定された場合（`TerminalTool.isReadOnlyCommand`）に**のみ**確認なしで実行されます。コマンド連結（`;`, `&&`, `\|\|`, `&`）、リダイレクト（`>`, `<`）、サブシェル（`$(...)`, バッククォート）、スクリプトブロック（`{ ... }`）、複数行スクリプト、または状態を変更するコマンドは自動的に `[y/N]` 承認を要求します。 |
| **高リスクコマンド警告** | 破壊的なパターン（`rm -rf`, `Remove-Item -Recurse -Force`, `del /s`, `shutdown`, `format`, `sudo`, `curl \| sh` など）には、確認プロンプトの前に太字の赤色で **`[HIGH RISK COMMAND]`** 警告を表示します。 |
| **TypeSafe JEV による意味審査** | `TYPESAFE_API_KEY` を設定すると、TypeSafe JEV モデルが実行前に読み取り専用コマンドの意味的な安全性を追加で審査します。`typesafe.routing.confirm-actions` に `terminal/execute` を追加すれば、*すべての*コマンドで確認を求めることもできます。 |
| **承認者なしでは副作用を禁止** | 対話型ターミナル以外（ワンショット `--message` モードや HTTP `chat` アクション）では人間による承認ができないため、状態を変更するシェルコマンドやファイル書き込みは拒否されます。 |
| **ワークスペース制限付きファイル操作** | エージェントの `read` / `write` アクションは `agent.workspace`（デフォルトはカレントディレクトリ）内に制限され、`application.properties`、`.agent_history.json`、`..` パストラバーサル、ルート外へ抜けるシンボリックリンクをブロックします。 |

---

## 前提条件

- **Java 17** 以上
- **Maven 3.6+**（または同梱の `./mvnw` / `mvnw.cmd` ラッパー）
- **Google Gemini** API キー（または **OpenAI 互換** API キーとエンドポイント）

---

## クイックスタート

### 1. クローンとビルド

```bash
git clone https://github.com/tinystruct/tinystruct-smart-terminal.git
cd tinystruct-smart-terminal
./mvnw package          # ビルド・テスト実行・lib/ への依存コピー
```

*（Windows PowerShell では `.\mvnw.cmd package` を使用してください。）*

### 2. API キーを設定して起動

**Windows (PowerShell):**

```powershell
$env:GEMINI_API_KEY = "your-api-key"
.\bin\dispatcher.cmd chat
```

**Linux / macOS:**

```bash
export GEMINI_API_KEY="your-api-key"
bin/dispatcher chat
```

### 3. プロンプトを試してみる

- `現在使用している OS とシェル、カレントディレクトリの中身を教えて`
- `メモリ使用量が多い上位 5 つのプロセスを表示して`
- `このフォルダ内で 10MB より大きい .log ファイルをすべて探して`
- `demo というフォルダを作成して、中に hello.txt を置いて` *（`[y/N]` 承認プロンプトが表示されます）*

---

## 使い方

### 対話型 CLI セッション

```bash
bin/dispatcher chat        # Linux / macOS
bin\dispatcher.cmd chat    # Windows
```

組み込みセッションコマンド：
- `clear` — 会話履歴（`.agent_history.json`）をリセットします。
- `exit` または `quit` — セッションを終了します。

### 単一メッセージ（ワンショット）モード

```bash
bin/dispatcher chat --message "カレントディレクトリのファイル一覧を表示して"
```

フォーマットされた回答を表示して即座に終了します。対話的な承認ができないため、読み取り専用コマンドのみ許可されます。

### HTTP + SSE モード

tinystruct 組み込みの HTTP サーバーで SmartTerminal を起動します：

```bash
bin/dispatcher start --import org.tinystruct.system.HttpServer --import org.tinystruct.app.SmartTerminal
```

HTTP 経由で `chat` アクション（`?q=chat&message=...`）を呼び出すと、トークンの差分が Server-Sent Events（SSE）でリアルタイム配信され、最終レスポンスとして生の Markdown が返されます。ワンショットモードと同様、対話承認者なしでの状態変更コマンドは拒否されます。

### スタンドアロン MCP サーバーモード

外部の MCP クライアントから接続できるよう、MCP ターミナルサーバーのみを起動します：

```bash
bin/dispatcher start --import org.tinystruct.system.HttpServer --import org.tinystruct.app.SmartTerminalServer
```

---

## 設定

すべての設定は [`src/main/resources/application.properties`](src/main/resources/application.properties) にあります。`$_NAME` 形式で記述された値は、環境変数 `NAME` から自動的に解決されます。

```properties
# LLM
agent.api_key=$_GEMINI_API_KEY
agent.model=gemini-3.5-flash-lite
# agent.api_url=...                   # OpenAI 互換エンドポイント（未指定時は Gemini）
# agent.workspace=.                   # read/write ファイル操作のルートディレクトリ
# agent.skill_file=path/to/SKILL.md   # 任意：システムプロンプトに追加する Markdown ファイル

# ターミナル実行設定
terminal.shell=                       # 任意：シェルの上書き（例: pwsh, /bin/zsh）
terminal.timeout.seconds=30           # デフォルトのコマンドタイムアウト秒数（最大 300）

# 内部 MCP サーバー（本番環境ではトークンを変更してください）
mcp.server.url=http://localhost:8080/
mcp.auth.token=123456

# 承認ルール（TypeSafe / JEV）
typesafe.routing.confirm-actions=     # terminal/execute を追加すると全コマンドで確認を要求
typesafe.api-key=$_TYPESAFE_API_KEY   # 任意：読み取り専用コマンドの意味審査
```

| プロパティ | デフォルト | 説明 |
|---|---|---|
| `agent.api_key` | `$_GEMINI_API_KEY` | Gemini または OpenAI 互換プロバイダの API キー。 |
| `agent.model` | `gemini-3.5-flash-lite` | LLM API に送信するモデル識別子。 |
| `agent.api_url` | *（空 — Gemini）* | カスタム OpenAI 互換 Chat Completions URL。 |
| `agent.workspace` | `.` | `read` / `write` ファイル操作を制限するルートディレクトリ。 |
| `agent.skill_file` | *（空）* | システムプロンプトに注入する Markdown ファイルのパス。 |
| `terminal.shell` | *（OS デフォルト）* | 使用するシェル実行ファイルの上書き（`pwsh`, `/bin/zsh`, `cmd.exe` など）。 |
| `terminal.timeout.seconds` | `30` | コマンド単位のデフォルトタイムアウト秒数（上限 `300`）。 |
| `mcp.server.url` | `http://localhost:8080/` | 組み込みまたはリモート MCP サーバーの URL。 |
| `mcp.auth.token` | `123456` | MCP 認証用 Bearer トークン（**本番環境では必ず変更**）。 |
| `typesafe.api-key` | `$_TYPESAFE_API_KEY` | コマンド意味審査用の任意 TypeSafe JEV API キー。 |
| `typesafe.routing.confirm-actions` | *（空）* | 常に確認を要求するアクションのカンマ区切りリスト（例: `terminal/execute`）。 |

---

## MCP で公開されるツール

| ツール | パラメータ | 用途 |
|---|---|---|
| `terminal/info` | *（なし）* | OS、アーキテクチャ、ホスト名、ユーザー、デフォルトシェル、現在の作業ディレクトリを返します。 |
| `terminal/cwd` | *（なし）* | 現在のセッション作業ディレクトリを返します。 |
| `terminal/cd` | `path` *（必須）* | セッションの作業ディレクトリを変更します。 |
| `terminal/execute` | `command` *（必須）*, `cwd`, `timeout` | 任意の作業ディレクトリとタイムアウト（デフォルト `30s`、最大 `300s`）を指定してシェルコマンドを実行します。 |

---

## プロジェクト構成

```text
tinystruct-smart-terminal/
├── src/main/java/org/tinystruct/app/
│   ├── SmartTerminal.java            # 対話型 CLI、HTTP/SSE エージェント、LLM ストリーミング、Markdown 描画、承認ゲート
│   ├── SmartTerminalServer.java      # ターミナルツールを登録する MCP サーバー
│   └── tools/
│       └── TerminalTool.java         # MCP シェルツール、クロスプラットフォーム実行器、読み取り専用・高リスク分類器
├── src/main/resources/
│   └── application.properties        # エージェント・ターミナル・MCP・TypeSafe の設定
├── src/test/java/org/tinystruct/app/
│   ├── CompletionTest.java           # 補完テスト
│   ├── StreamRendererTest.java       # ストリーミング Markdown 描画とツール呼び出し非表示テスト
│   └── tools/
│       └── TerminalToolSafetyTest.java  # 読み取り専用・高リスク分類器のテスト
└── static/
    └── banner.png                    # プロジェクトバナー
```

---

## テスト

Maven で JUnit 5 テストスイートを実行します：

```bash
./mvnw test       # Linux / macOS
.\mvnw.cmd test   # Windows
```

---

## ライセンス

**Apache License 2.0** の下でライセンスされています。詳細は [LICENSE](LICENSE) をご覧ください。

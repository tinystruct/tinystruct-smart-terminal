
# Smart terminal - Natural Language OS Agent
![Banner](static/banner.png)

Smart terminal is an AI terminal agent built on the [tinystruct](https://github.com/tinystruct/tinystruct) framework (`1.7.40`), modeled after [SmartDBA](https://github.com/tinystruct/tinystruct-smart-dba). Ask your computer to perform tasks in plain English ("show me the top 5 processes by memory", "find all `.log` files larger than 10MB", "check git status and recent commits"); the agent translates your request into OS-appropriate shell commands, runs them through MCP terminal tools, and streams the results as formatted Markdown in your terminal.

## Features

- **Interactive CLI**: Streams the model's reply live and renders Markdown (headings, lists, code blocks, tables) with ANSI colors.
- **Cross-platform shell execution over MCP**: Uses PowerShell (`powershell.exe`) on Windows and `/bin/bash` (or `/bin/sh`) on Linux/macOS, with configurable shell override and per-command timeout.
- **Session working directory**: Tracks working directory changes across turns via `terminal/cd` and `terminal/cwd`.
- **Gemini or OpenAI-compatible LLMs**: Defaults to Gemini (`gemini-3.5-flash-lite`).
- **HTTP + SSE**: The same `chat` action is available over HTTP, with token-by-token updates pushed over Server-Sent Events.
- **Conversation memory**: History is kept between turns in `.agent_history.json`; an optional skill file adds extra guidance for the model.

## Safety Model

The model's output is treated as untrusted input.

- **Read-only classifier (deterministic floor):** `terminal/execute` runs without a prompt only when the command is provably read-only (`TerminalTool.isReadOnlyCommand`). Any command chaining (`;`, `&&`, `||`, `&`), redirection (`>`, `<`), subshells (`$(...)`, backticks), script blocks (`{ ... }`), multi-line scripts, or mutating commands automatically require `[y/N]` approval.
- **High-risk warnings:** Destructive patterns (such as `rm -rf`, `Remove-Item -Recurse -Force`, `del /s`, `shutdown`, `format`, `sudo`, `curl | sh`) display a bold red `[HIGH RISK COMMAND]` warning before prompting for confirmation.
- **Optional TypeSafe JEV second opinion:** If `TYPESAFE_API_KEY` is configured, the JEV model also reviews read-only commands semantically before execution.
- **No approver, no side effects:** Outside the interactive terminal (for example the HTTP `chat` action), there is no human to approve, so state-changing shell commands and file writes are refused.
- **Confined workspace file actions:** The agent's `read` and `write` actions are restricted to `agent.workspace` (default: working directory), blocking `application.properties`, `.agent_history.json`, `..` traversal, and symlinks escaping the root.

## Prerequisites

- Java 17 or higher
- Maven 3.6+ (or use the bundled `mvnw` / `mvnw.cmd`)
- A Google Gemini or OpenAI-compatible API key

## Quick Start

```bash
cd tinystruct-smart-terminal
./mvnw package          # builds, runs tests, and copies dependencies into lib/
```

On Windows PowerShell:

```powershell
cd tinystruct-smart-terminal
.\mvnw.cmd package
$env:GEMINI_API_KEY = "your-key"
.\bin\dispatcher.cmd chat
```

On Linux / macOS:

```bash
export GEMINI_API_KEY=your-key
bin/dispatcher chat
```

Then try:
- `what OS and shell am I running, and what is in the current directory?`
- `show me the top 5 processes using the most memory`
- `create a folder called demo and put a hello.txt file inside it` *(asks for `[y/N]` approval)*

## Configuration

Settings live in `src/main/resources/application.properties`. Values written as `$_NAME` are read from environment variable `NAME`.

```properties
# LLM
agent.api_key=$_GEMINI_API_KEY
agent.model=gemini-3.5-flash-lite
# agent.api_url=...                   # OpenAI-compatible endpoint; defaults to Gemini
# agent.workspace=.                   # root for the agent's read/write file actions
# agent.skill_file=path/to/SKILL.md   # extra guidance for the model

# Terminal execution
terminal.shell=                       # optional override (e.g. pwsh, /bin/zsh)
terminal.timeout.seconds=30           # default command timeout (max 300)

# Internal MCP server (change token in production)
mcp.server.url=http://localhost:8080/
mcp.auth.token=123456

# Approval rules (TypeSafe / JEV)
typesafe.routing.confirm-actions=     # add terminal/execute to confirm EVERY command
typesafe.api-key=$_TYPESAFE_API_KEY   # optional semantic review for read-only commands
```

## Usage

### Interactive session
```bash
bin/dispatcher chat        # Linux / macOS
bin\dispatcher.cmd chat    # Windows
```
Commands: `clear` resets conversation history; `exit` or `quit` leaves.

### Single message
```bash
bin/dispatcher chat --message "List files in the current directory"
```
Prints the answer and exits. One-shot and HTTP modes cannot prompt for approval, so they only allow read-only commands.

## Tools Exposed Over MCP

| Tool | Purpose |
|---|---|
| `terminal/info` | OS, architecture, hostname, user, default shell, and current directory |
| `terminal/cwd` | Get current working directory |
| `terminal/cd` | Change session working directory |
| `terminal/execute` | Execute a shell command (with optional `cwd` and `timeout`) |

## Project Layout

- `src/main/java/org/tinystruct/app/SmartTerminal.java` — interactive CLI, LLM streaming, Markdown renderer, approval gate.
- `src/main/java/org/tinystruct/app/SmartTerminalServer.java` — MCP server registering the terminal tools.
- `src/main/java/org/tinystruct/app/tools/TerminalTool.java` — MCP shell tools, cross-platform runner, read-only & high-risk classifiers.

## Testing

```bash
./mvnw test       # Linux / macOS
.\mvnw.cmd test   # Windows
```

## License

Apache License 2.0. See [LICENSE](LICENSE).


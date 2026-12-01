<div align="center">

# SmartTerminal — 자연어 OS 에이전트

**[tinystruct](https://github.com/tinystruct/tinystruct) 기반으로 MCP 셸 도구를 통해 자연어로 컴퓨터를 제어하는 AI 터미널 에이전트.**

[![Java](https://img.shields.io/badge/Java-17%2B-orange?logo=openjdk)](https://openjdk.org/)
[![tinystruct](https://img.shields.io/badge/tinystruct-1.7.40-blue)](https://github.com/tinystruct/tinystruct)
[![MCP](https://img.shields.io/badge/Protocol-MCP-purple)](https://modelcontextprotocol.io/)
[![License](https://img.shields.io/badge/License-Apache%202.0-green)](LICENSE)

[English](README.md) | [简体中文](README.zh-CN.md) | [日本語](README.ja.md) | **한국어** | [Español](README.es.md) | [Français](README.fr.md) | [Deutsch](README.de.md)

![SmartTerminal Banner](static/banner.png)

</div>

---

**SmartTerminal**은 [tinystruct](https://github.com/tinystruct/tinystruct) Java 프레임워크(`1.7.40`) 위에 구축되고 [SmartDBA](https://github.com/tinystruct/tinystruct-smart-dba)를 모델로 한 AI 터미널 에이전트입니다. *"메모리를 가장 많이 사용하는 상위 5개 프로세스를 보여줘"*, *"10MB보다 큰 `.log` 파일을 모두 찾아줘"*, *"git 상태와 최근 커밋을 확인해줘"*처럼 자연어로 요청하면, SmartTerminal이 운영체제에 맞는 셸 명령으로 변환하고 [Model Context Protocol (MCP)](https://modelcontextprotocol.io/) 터미널 도구를 통해 실행한 뒤, 결과를 ANSI 색상이 적용된 Markdown으로 터미널에 실시간 스트리밍합니다.

---

## 목차

- [주요 기능](#주요-기능)
- [동작 방식](#동작-방식)
- [안전 모델](#안전-모델)
- [사전 요구 사항](#사전-요구-사항)
- [빠른 시작](#빠른-시작)
- [사용 방법](#사용-방법)
- [설정](#설정)
- [MCP로 노출되는 도구](#mcp로-노출되는-도구)
- [프로젝트 구조](#프로젝트-구조)
- [테스트](#테스트)
- [라이선스](#라이선스)

---

## 주요 기능

- **스트리밍 대화형 CLI**: 모델 응답을 청크 단위로 실시간 수신하여 ANSI 색상 Markdown(제목, 목록, 구문 강조 코드 블록, 표)으로 렌더링하며, 내부 JSON 도구 호출 블록은 자동으로 숨깁니다.
- **MCP 기반 크로스 플랫폼 셸 실행**: Windows에서는 PowerShell(UTF-8 출력 `powershell.exe`), Linux/macOS에서는 `/bin/bash`(또는 `/bin/sh`)를 자동 사용하며, 셸 재정의 및 명령별 타임아웃(기본 `30초`, 최대 `300초`)을 지원합니다.
- **세션 작업 디렉터리 유지**: `terminal/cd` 및 `terminal/cwd`를 통해 대화 턴 전반에 걸쳐 작업 디렉터리 변경 사항을 추적합니다.
- **유연한 LLM 지원**: 기본적으로 Google Gemini(`gemini-3.5-flash-lite`)를 사용하며, `agent.api_url` 설정으로 모든 OpenAI 호환 API 엔드포인트를 연결할 수 있습니다.
- **CLI 및 HTTP + SSE 듀얼 모드**: 터미널 대화형/단발성 실행은 물론, HTTP를 통해 `chat` 액션을 제공하고 Server-Sent Events(SSE)로 토큰을 실시간 스트리밍할 수 있습니다.
- **대화 메모리 및 커스텀 스킬**: 대화 기록을 `.agent_history.json`에 저장하며, 선택적 Markdown 스킬 파일(`agent.skill_file`)로 시스템 프롬프트에 도메인 지침을 추가할 수 있습니다.
- **심층 방어(Defense-in-Depth) 안전성**: 결정론적 읽기 전용 명령 분류기, 고위험 경고, 대화형 `[y/N]` 승인, 선택적 TypeSafe JEV 의미 검토, 워크스페이스 제한 파일 작업을 결합합니다.

---

## 동작 방식

```mermaid
flowchart LR
    User["사용자 (CLI / HTTP + SSE)"] --> Agent["SmartTerminal 에이전트\n(LLM 스트리밍 + Markdown 렌더러)"]
    Agent --> Gate{"안전 게이트\n(읽기 전용 분류기 +\n선택 TypeSafe JEV)"}
    Gate -- "읽기 전용" --> MCP["SmartTerminalServer\n(MCP 서버)"]
    Gate -- "변경 / 고위험" --> Prompt["대화형 [y/N] 승인"]
    Prompt -- "승인됨" --> MCP
    MCP --> Tool["TerminalTool\n(PowerShell / Bash)"]
    Tool --> OS["운영체제"]
```

---

## 안전 모델

모델의 출력은 항상 신뢰할 수 없는 입력으로 간주됩니다. SmartTerminal은 여러 독립적인 안전장치를 적용합니다:

| 계층 | 보호 내용 |
|---|---|
| **결정론적 읽기 전용 기준** | `terminal/execute`는 명령이 명확히 읽기 전용으로 판별될 때(`TerminalTool.isReadOnlyCommand`)**만** 확인 없이 실행됩니다. 명령 체이닝(`;`, `&&`, `\|\|`, `&`), 리디렉션(`>`, `<`), 서브셸(`$(...)`, 백틱), 스크립트 블록(`{ ... }`), 여러 줄 스크립트, 또는 상태를 변경하는 명령은 자동으로 `[y/N]` 승인을 요청합니다. |
| **고위험 명령 경고** | 파괴적인 패턴(`rm -rf`, `Remove-Item -Recurse -Force`, `del /s`, `shutdown`, `format`, `sudo`, `curl \| sh` 등)은 확인을 묻기 전에 굵은 빨간색 **`[HIGH RISK COMMAND]`** 경고를 표시합니다. |
| **TypeSafe JEV 의미 검토** | `TYPESAFE_API_KEY`가 설정된 경우, TypeSafe JEV 모델이 실행 전 읽기 전용 명령을 의미론적으로 한 번 더 검토합니다. `typesafe.routing.confirm-actions`에 `terminal/execute`를 추가하면 *모든* 명령에 대해 승인을 요구할 수 있습니다. |
| **승인자 없이는 부작용 차단** | 대화형 터미널 외부(단발성 `--message` 모드 또는 HTTP `chat` 액션)에서는 승인할 사용자가 없으므로 상태를 변경하는 셸 명령과 파일 쓰기가 거부됩니다. |
| **워크스페이스 제한 파일 작업** | 에이전트의 `read` 및 `write` 액션은 `agent.workspace`(기본값: 현재 작업 디렉터리) 내부로 제한되며, `application.properties`, `.agent_history.json`, `..` 경로 탐색, 루트 밖으로 벗어나는 심볼릭 링크를 차단합니다. |

---

## 사전 요구 사항

- **Java 17** 이상
- **Maven 3.6+** (또는 포함된 `./mvnw` / `mvnw.cmd` 래퍼 사용)
- **Google Gemini** API 키 (또는 **OpenAI 호환** API 키 및 엔드포인트)

---

## 빠른 시작

### 1. 클론 및 빌드

```bash
git clone https://github.com/tinystruct/tinystruct-smart-terminal.git
cd tinystruct-smart-terminal
./mvnw package          # 빌드, 테스트 실행 및 lib/에 의존성 복사
```

*(Windows PowerShell에서는 `.\mvnw.cmd package`를 사용하세요.)*

### 2. API 키 설정 및 실행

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

### 3. 예시 프롬프트

- `현재 실행 중인 OS와 셸이 무엇이고, 현재 디렉터리에 어떤 파일이 있나요?`
- `메모리를 가장 많이 사용하는 상위 5개 프로세스를 보여줘`
- `이 폴더에서 10MB보다 큰 .log 파일을 모두 찾아줘`
- `demo 폴더를 만들고 그 안에 hello.txt 파일을 생성해줘` *(`[y/N]` 승인 요청)*

---

## 사용 방법

### 대화형 CLI 세션

```bash
bin/dispatcher chat        # Linux / macOS
bin\dispatcher.cmd chat    # Windows
```

내장 세션 명령어:
- `clear` — 대화 기록(`.agent_history.json`)을 초기화합니다.
- `exit` 또는 `quit` — 세션을 종료합니다.

### 단일 메시지(원샷) 모드

```bash
bin/dispatcher chat --message "현재 디렉터리의 파일 목록을 보여줘"
```

포맷된 응답을 출력하고 즉시 종료합니다. 대화형 승인을 요청할 수 없으므로 읽기 전용 명령만 허용됩니다.

### HTTP + SSE 모드

tinystruct 내장 HTTP 서버를 통해 SmartTerminal을 제공합니다:

```bash
bin/dispatcher start --import org.tinystruct.system.HttpServer --import org.tinystruct.app.SmartTerminal
```

HTTP로 `chat` 액션(`?q=chat&message=...`)을 호출하면 실시간 토큰 델타가 Server-Sent Events(SSE)로 전송되며 최종 응답은 원본 Markdown으로 반환됩니다. 원샷 모드와 마찬가지로 대화형 승인자가 없으므로 상태 변경 명령은 거부됩니다.

### 독립 실행형 MCP 서버 모드

외부 MCP 클라이언트가 연결할 수 있도록 MCP 터미널 서버만 단독 배포합니다:

```bash
bin/dispatcher start --import org.tinystruct.system.HttpServer --import org.tinystruct.app.SmartTerminalServer
```

---

## 설정

모든 설정은 [`src/main/resources/application.properties`](src/main/resources/application.properties)에 있습니다. `$_NAME` 형식으로 작성된 값은 환경 변수 `NAME`에서 자동으로 읽어옵니다.

```properties
# LLM
agent.api_key=$_GEMINI_API_KEY
agent.model=gemini-3.5-flash-lite
# agent.api_url=...                   # OpenAI 호환 엔드포인트 (기본값: Gemini)
# agent.workspace=.                   # read/write 파일 작업의 루트 디렉터리
# agent.skill_file=path/to/SKILL.md   # 선택: 시스템 프롬프트에 추가할 Markdown 파일

# 터미널 실행
terminal.shell=                       # 선택: 셸 재정의 (예: pwsh, /bin/zsh)
terminal.timeout.seconds=30           # 기본 명령 타임아웃 초 (최대 300)

# 내부 MCP 서버 (운영 환경에서는 토큰을 변경하세요)
mcp.server.url=http://localhost:8080/
mcp.auth.token=123456

# 승인 규칙 (TypeSafe / JEV)
typesafe.routing.confirm-actions=     # terminal/execute 추가 시 모든 명령 승인 요구
typesafe.api-key=$_TYPESAFE_API_KEY   # 선택: 읽기 전용 명령 의미 검토
```

| 속성 | 기본값 | 설명 |
|---|---|---|
| `agent.api_key` | `$_GEMINI_API_KEY` | Gemini 또는 OpenAI 호환 제공업체의 API 키. |
| `agent.model` | `gemini-3.5-flash-lite` | LLM API로 전송할 모델 식별자. |
| `agent.api_url` | *(비어 있음 — Gemini)* | 커스텀 OpenAI 호환 Chat Completions URL. |
| `agent.workspace` | `.` | `read` 및 `write` 파일 작업을 제한하는 루트 디렉터리. |
| `agent.skill_file` | *(비어 있음)* | 시스템 프롬프트에 주입할 Markdown 파일 경로. |
| `terminal.shell` | *(OS 기본값)* | 사용할 셸 실행 파일 재정의(`pwsh`, `/bin/zsh`, `cmd.exe` 등). |
| `terminal.timeout.seconds` | `30` | 명령별 기본 타임아웃 초(최대 `300`). |
| `mcp.server.url` | `http://localhost:8080/` | 내장 또는 원격 MCP 서버 URL. |
| `mcp.auth.token` | `123456` | MCP 인증 Bearer 토큰(**운영 환경에서 반드시 변경**). |
| `typesafe.api-key` | `$_TYPESAFE_API_KEY` | 명령 의미 검토용 선택 TypeSafe JEV API 키. |
| `typesafe.routing.confirm-actions` | *(비어 있음)* | 항상 승인이 필요한 액션의 쉼표 구분 목록(예: `terminal/execute`). |

---

## MCP로 노출되는 도구

| 도구 | 매개변수 | 설명 |
|---|---|---|
| `terminal/info` | *(없음)* | OS, 아키텍처, 호스트명, 사용자, 기본 셸 및 현재 작업 디렉터리를 반환합니다. |
| `terminal/cwd` | *(없음)* | 현재 세션 작업 디렉터리를 반환합니다. |
| `terminal/cd` | `path` *(필수)* | 세션 작업 디렉터리를 변경합니다. |
| `terminal/execute` | `command` *(필수)*, `cwd`, `timeout` | 선택적 작업 디렉터리 및 타임아웃(기본 `30초`, 최대 `300초`)으로 셸 명령을 실행합니다. |

---

## 프로젝트 구조

```text
tinystruct-smart-terminal/
├── src/main/java/org/tinystruct/app/
│   ├── SmartTerminal.java            # 대화형 CLI, HTTP/SSE 에이전트, LLM 스트리밍, Markdown 렌더러, 승인 게이트
│   ├── SmartTerminalServer.java      # 터미널 도구를 등록하는 MCP 서버
│   └── tools/
│       └── TerminalTool.java         # MCP 셸 도구, 크로스 플랫폼 실행기, 읽기 전용 및 고위험 분류기
├── src/main/resources/
│   └── application.properties        # 에이전트, 터미널, MCP 및 TypeSafe 설정
├── src/test/java/org/tinystruct/app/
│   ├── CompletionTest.java           # 자동완성 테스트
│   ├── StreamRendererTest.java       # 스트리밍 Markdown 및 도구 호출 숨김 테스트
│   └── tools/
│       └── TerminalToolSafetyTest.java  # 읽기 전용 및 고위험 분류기 테스트
└── static/
    └── banner.png                    # 프로젝트 배너
```

---

## 테스트

Maven으로 JUnit 5 테스트 스위트를 실행합니다:

```bash
./mvnw test       # Linux / macOS
.\mvnw.cmd test   # Windows
```

---

## 라이선스

**Apache License 2.0** 라이선스에 따라 배포됩니다. 자세한 내용은 [LICENSE](LICENSE)를 참조하세요.

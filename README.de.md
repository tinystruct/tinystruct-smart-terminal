<div align="center">

# SmartTerminal — Natürlichsprachlicher OS-Agent

**Steuere deinen Computer in natürlicher Sprache über MCP-Shell-Tools, angetrieben von [tinystruct](https://github.com/tinystruct/tinystruct).**

[![Java](https://img.shields.io/badge/Java-17%2B-orange?logo=openjdk)](https://openjdk.org/)
[![tinystruct](https://img.shields.io/badge/tinystruct-1.7.40-blue)](https://github.com/tinystruct/tinystruct)
[![MCP](https://img.shields.io/badge/Protocol-MCP-purple)](https://modelcontextprotocol.io/)
[![License](https://img.shields.io/badge/License-Apache%202.0-green)](LICENSE)

[English](README.md) | [简体中文](README.zh-CN.md) | [日本語](README.ja.md) | [한국어](README.ko.md) | [Español](README.es.md) | [Français](README.fr.md) | **Deutsch**

![SmartTerminal Banner](static/banner.png)

</div>

---

**SmartTerminal** ist ein KI-Terminal-Agent auf Basis des Java-Frameworks [tinystruct](https://github.com/tinystruct/tinystruct) (`1.7.40`), inspiriert von [SmartDBA](https://github.com/tinystruct/tinystruct-smart-dba). Gib deinem Computer Aufgaben in natürlicher Sprache — *„Zeige mir die 5 Prozesse mit dem höchsten Speicherverbrauch“*, *„Finde alle `.log`-Dateien größer als 10 MB“* oder *„Prüfe git status und die letzten Commits“* — und SmartTerminal übersetzt deine Anfrage in passende Shell-Befehle für dein Betriebssystem, führt sie über [Model Context Protocol (MCP)](https://modelcontextprotocol.io/) Terminal-Tools aus und streamt die Ergebnisse als ANSI-formatiertes Markdown direkt in dein Terminal.

---

## Inhaltsverzeichnis

- [Funktionen](#funktionen)
- [Funktionsweise](#funktionsweise)
- [Sicherheitsmodell](#sicherheitsmodell)
- [Voraussetzungen](#voraussetzungen)
- [Schnellstart](#schnellstart)
- [Verwendung](#verwendung)
- [Konfiguration](#konfiguration)
- [Über MCP bereitgestellte Tools](#über-mcp-bereitgestellte-tools)
- [Projektstruktur](#projektstruktur)
- [Tests](#tests)
- [Lizenz](#lizenz)

---

## Funktionen

- **Interaktive Streaming-CLI**: Rendert Modellantworten live Stück für Stück als ANSI-farbiges Markdown (Überschriften, Listen, syntaxhervorgehobene Codeblöcke und Tabellen) und blendet interne JSON-Tool-Aufrufe aus.
- **Plattformübergreifende Shell-Ausführung über MCP**: Nutzt unter Windows automatisch PowerShell (`powershell.exe` mit UTF-8-Ausgabe) und unter Linux/macOS `/bin/bash` (oder `/bin/sh`), mit konfigurierbarem Shell-Override und Timeout pro Befehl (Standard `30s`, max. `300s`).
- **Zustandsbehaftetes Arbeitsverzeichnis**: Verfolgt Verzeichniswechsel über mehrere Dialogschritte hinweg mittels `terminal/cd` und `terminal/cwd`.
- **Flexible LLM-Unterstützung**: Verwendet standardmäßig Google Gemini (`gemini-3.5-flash-lite`) und unterstützt über `agent.api_url` jeden OpenAI-kompatiblen API-Endpunkt.
- **Dual-Modus CLI & HTTP + SSE**: Nutze SmartTerminal interaktiv im Terminal, als Einmal-Abfrage oder über HTTP mit Live-Token-Streaming per Server-Sent Events (SSE).
- **Gesprächsgedächtnis & eigene Skills**: Speichert den Verlauf in `.agent_history.json` und unterstützt eine optionale Markdown-Skill-Datei (`agent.skill_file`) für domänenspezifische Hinweise im System-Prompt.
- **Mehrstufige Sicherheit (Defense-in-Depth)**: Kombiniert deterministische Nur-Lese-Klassifikation, Hochrisiko-Warnungen, interaktive `[y/N]`-Freigabe, optionale semantische Prüfung via TypeSafe JEV und auf den Workspace beschränkte Dateiaktionen.

---

## Funktionsweise

```mermaid
flowchart LR
    User["Benutzer (CLI / HTTP + SSE)"] --> Agent["SmartTerminal-Agent\n(LLM-Streaming + Markdown-Renderer)"]
    Agent --> Gate{"Sicherheits-Gate\n(Nur-Lese-Klassifikator +\nOptionales TypeSafe JEV)"}
    Gate -- "Nur lesen" --> MCP["SmartTerminalServer\n(MCP-Server)"]
    Gate -- "Ändernd / Hochrisiko" --> Prompt["Interaktive [y/N]-Bestätigung"]
    Prompt -- "Genehmigt" --> MCP
    MCP --> Tool["TerminalTool\n(PowerShell / Bash)"]
    Tool --> OS["Betriebssystem"]
```

---

## Sicherheitsmodell

Die Ausgabe des Sprachmodells wird stets als nicht vertrauenswürdige Eingabe behandelt. SmartTerminal setzt mehrere unabhängige Schutzmechanismen durch:

| Ebene | Schutz |
|---|---|
| **Deterministische Nur-Lese-Grenze** | `terminal/execute` läuft **nur** dann ohne Rückfrage, wenn der Befehl nachweislich rein lesend ist (`TerminalTool.isReadOnlyCommand`). Jede Befehlsverkettung (`;`, `&&`, `\|\|`, `&`), Umleitung (`>`, `<`), Subshell (`$(...)`, Backticks), Skriptblöcke (`{ ... }`), mehrzeilige Skripte oder ändernde Befehle erfordern automatisch eine `[y/N]`-Bestätigung. |
| **Hochrisiko-Warnungen** | Destruktive Muster (wie `rm -rf`, `Remove-Item -Recurse -Force`, `del /s`, `shutdown`, `format`, `sudo`, `curl \| sh`) zeigen vor der Bestätigungsabfrage eine fettgedruckte rote Warnung **`[HIGH RISK COMMAND]`** an. |
| **Semantische Prüfung mit TypeSafe JEV** | Ist `TYPESAFE_API_KEY` konfiguriert, prüft das TypeSafe-JEV-Modell Nur-Lese-Befehle vor der Ausführung zusätzlich semantisch. Mit `terminal/execute` in `typesafe.routing.confirm-actions` kannst du außerdem für *jeden* Befehl eine Bestätigung erzwingen. |
| **Kein Prüfer, keine Nebeneffekte** | Außerhalb eines interaktiven Terminals (z. B. im One-Shot-Modus `--message` oder über HTTP `chat`) kann kein Mensch bestätigen; zustandsändernde Shell-Befehle und Schreibvorgänge werden daher abgelehnt. |
| **Eingegrenzte Workspace-Dateiaktionen** | Die Aktionen `read` und `write` sind auf `agent.workspace` (Standard: aktuelles Arbeitsverzeichnis) beschränkt und blockieren `application.properties`, `.agent_history.json`, `..`-Pfadtraversal sowie Symlinks außerhalb des Stammverzeichnisses. |

---

## Voraussetzungen

- **Java 17** oder höher
- **Maven 3.6+** (oder der enthaltene Wrapper `./mvnw` / `mvnw.cmd`)
- Ein **Google Gemini** API-Schlüssel (oder ein **OpenAI-kompatibler** API-Schlüssel samt Endpunkt)

---

## Schnellstart

### 1. Klonen und Bauen

```bash
git clone https://github.com/tinystruct/tinystruct-smart-terminal.git
cd tinystruct-smart-terminal
./mvnw package          # baut das Projekt, führt Tests aus und kopiert Abhängigkeiten nach lib/
```

*(Unter Windows PowerShell verwende `.\mvnw.cmd package`.)*

### 2. API-Schlüssel setzen und Starten

**Windows (PowerShell):**

```powershell
$env:GEMINI_API_KEY = "dein-api-schluessel"
.\bin\dispatcher.cmd chat
```

**Linux / macOS:**

```bash
export GEMINI_API_KEY="dein-api-schluessel"
bin/dispatcher chat
```

### 3. Beispielanfragen ausprobieren

- `Welches Betriebssystem und welche Shell nutze ich, und was liegt im aktuellen Verzeichnis?`
- `Zeige mir die 5 Prozesse mit dem höchsten Arbeitsspeicherverbrauch`
- `Finde alle .log-Dateien größer als 10 MB in diesem Ordner`
- `Erstelle einen Ordner namens demo und lege eine Datei hello.txt darin an` *(fragt nach `[y/N]`-Bestätigung)*

---

## Verwendung

### Interaktive CLI-Sitzung

```bash
bin/dispatcher chat        # Linux / macOS
bin\dispatcher.cmd chat    # Windows
```

Eingebaute Sitzungsbefehle:
- `clear` — setzt den Gesprächsverlauf (`.agent_history.json`) zurück.
- `exit` oder `quit` — beendet die Sitzung.

### Einzelnachricht (One-Shot-Modus)

```bash
bin/dispatcher chat --message "Liste alle Dateien im aktuellen Verzeichnis auf"
```

Gibt die formatierte Antwort aus und beendet sich sofort. Da keine interaktive Freigabe möglich ist, sind nur Nur-Lese-Befehle erlaubt.

### HTTP + SSE-Modus

Stelle SmartTerminal über den integrierten HTTP-Server von tinystruct bereit:

```bash
bin/dispatcher start --import org.tinystruct.system.HttpServer --import org.tinystruct.app.SmartTerminal
```

Rufe die Aktion `chat` per HTTP auf (`?q=chat&message=...`): Live-Token-Updates werden über Server-Sent Events (SSE) gesendet und die finale Antwort liefert rohes Markdown zurück. Wie im One-Shot-Modus werden ändernde Befehle ohne interaktiven Prüfer abgelehnt.

### Eigenständiger MCP-Server-Modus

Starte ausschließlich den MCP-Terminal-Server, damit externe MCP-Clients sich verbinden können:

```bash
bin/dispatcher start --import org.tinystruct.system.HttpServer --import org.tinystruct.app.SmartTerminalServer
```

---

## Konfiguration

Alle Einstellungen befinden sich in [`src/main/resources/application.properties`](src/main/resources/application.properties). Werte im Format `$_NAME` werden automatisch aus der Umgebungsvariable `NAME` geladen.

```properties
# LLM
agent.api_key=$_GEMINI_API_KEY
agent.model=gemini-3.5-flash-lite
# agent.api_url=...                   # OpenAI-kompatibler Endpunkt; Standard ist Gemini
# agent.workspace=.                   # Stammverzeichnis für read/write-Dateiaktionen
# agent.skill_file=path/to/SKILL.md   # optionale Markdown-Datei für den System-Prompt

# Terminal-Ausführung
terminal.shell=                       # optionaler Shell-Override (z. B. pwsh, /bin/zsh)
terminal.timeout.seconds=30           # Standard-Timeout pro Befehl in Sekunden (max. 300)

# Interner MCP-Server (Token in Produktion ändern)
mcp.server.url=http://localhost:8080/
mcp.auth.token=123456

# Freigaberegeln (TypeSafe / JEV)
typesafe.routing.confirm-actions=     # terminal/execute hinzufügen, um JEDEN Befehl zu bestätigen
typesafe.api-key=$_TYPESAFE_API_KEY   # optionale semantische Prüfung für Nur-Lese-Befehle
```

| Eigenschaft | Standard | Beschreibung |
|---|---|---|
| `agent.api_key` | `$_GEMINI_API_KEY` | API-Schlüssel für Gemini oder deinen OpenAI-kompatiblen Anbieter. |
| `agent.model` | `gemini-3.5-flash-lite` | Modellbezeichner für die LLM-API. |
| `agent.api_url` | *(leer — Gemini)* | Benutzerdefinierte OpenAI-kompatible Chat-Completions-URL. |
| `agent.workspace` | `.` | Stammverzeichnis zur Eingrenzung von `read`- und `write`-Aktionen. |
| `agent.skill_file` | *(leer)* | Pfad zu einer Markdown-Datei, die dem System-Prompt hinzugefügt wird. |
| `terminal.shell` | *(OS-Standard)* | Überschreibt die Shell-Binärdatei (`pwsh`, `/bin/zsh`, `cmd.exe` usw.). |
| `terminal.timeout.seconds` | `30` | Standard-Timeout pro Befehl in Sekunden (begrenzt auf `300`). |
| `mcp.server.url` | `http://localhost:8080/` | URL des eingebetteten oder externen MCP-Servers. |
| `mcp.auth.token` | `123456` | Bearer-Token für die MCP-Authentifizierung (**in Produktion ändern**). |
| `typesafe.api-key` | `$_TYPESAFE_API_KEY` | Optionaler TypeSafe-JEV-API-Schlüssel zur semantischen Prüfung. |
| `typesafe.routing.confirm-actions` | *(leer)* | Kommagetrennte Aktionen, die immer eine Bestätigung erfordern (z. B. `terminal/execute`). |

---

## Über MCP bereitgestellte Tools

| Tool | Parameter | Zweck |
|---|---|---|
| `terminal/info` | *(keine)* | Gibt Betriebssystem, Architektur, Hostname, Benutzer, Standard-Shell und aktuelles Verzeichnis zurück. |
| `terminal/cwd` | *(keine)* | Gibt das aktuelle Arbeitsverzeichnis der Sitzung zurück. |
| `terminal/cd` | `path` *(erforderlich)* | Ändert das Arbeitsverzeichnis der Sitzung. |
| `terminal/execute` | `command` *(erforderlich)*, `cwd`, `timeout` | Führt einen Shell-Befehl mit optionalem Arbeitsverzeichnis und Timeout aus (Standard `30s`, max. `300s`). |

---

## Projektstruktur

```text
tinystruct-smart-terminal/
├── src/main/java/org/tinystruct/app/
│   ├── SmartTerminal.java            # Interaktive CLI, HTTP/SSE-Agent, LLM-Streaming, Markdown-Renderer, Freigabe-Gate
│   ├── SmartTerminalServer.java      # MCP-Server zur Registrierung der Terminal-Tools
│   └── tools/
│       └── TerminalTool.java         # MCP-Shell-Tools, plattformübergreifender Runner, Nur-Lese- & Hochrisiko-Klassifikatoren
├── src/main/resources/
│   └── application.properties        # Konfiguration für Agent, Terminal, MCP und TypeSafe
├── src/test/java/org/tinystruct/app/
│   ├── CompletionTest.java           # Tests für Vervollständigung
│   ├── StreamRendererTest.java       # Tests für Streaming-Markdown & Ausblenden von Tool-Aufrufen
│   └── tools/
│       └── TerminalToolSafetyTest.java  # Tests für Nur-Lese- & Hochrisiko-Klassifikatoren
└── static/
    └── banner.png                    # Projekt-Banner
```

---

## Tests

Führe die JUnit-5-Testsuite mit Maven aus:

```bash
./mvnw test       # Linux / macOS
.\mvnw.cmd test   # Windows
```

---

## Lizenz

Lizenziert unter der **Apache License 2.0**. Details siehe [LICENSE](LICENSE).

<div align="center">

# SmartTerminal — Agente de Sistema Operativo en Lenguaje Natural

**Controla tu computadora en lenguaje natural mediante herramientas de shell MCP, impulsado por [tinystruct](https://github.com/tinystruct/tinystruct).**

[![Java](https://img.shields.io/badge/Java-17%2B-orange?logo=openjdk)](https://openjdk.org/)
[![tinystruct](https://img.shields.io/badge/tinystruct-1.7.40-blue)](https://github.com/tinystruct/tinystruct)
[![MCP](https://img.shields.io/badge/Protocol-MCP-purple)](https://modelcontextprotocol.io/)
[![License](https://img.shields.io/badge/License-Apache%202.0-green)](LICENSE)

[English](README.md) | [简体中文](README.zh-CN.md) | [日本語](README.ja.md) | [한국어](README.ko.md) | **Español** | [Français](README.fr.md) | [Deutsch](README.de.md)

![SmartTerminal Banner](static/banner.png)

</div>

---

**SmartTerminal** es un agente de terminal con IA construido sobre el framework Java [tinystruct](https://github.com/tinystruct/tinystruct) (`1.7.40`), inspirado en [SmartDBA](https://github.com/tinystruct/tinystruct-smart-dba). Pide a tu computadora que realice tareas cotidianas en lenguaje natural — *"muéstrame los 5 procesos que consumen más memoria"*, *"encuentra todos los archivos `.log` mayores de 10MB"* o *"revisa el estado de git y los commits recientes"* — y SmartTerminal traduce tu solicitud a comandos de shell adecuados para tu sistema operativo, los ejecuta mediante herramientas de terminal [Model Context Protocol (MCP)](https://modelcontextprotocol.io/) y transmite los resultados en vivo como Markdown con colores ANSI directamente en tu terminal.

---

## Tabla de Contenidos

- [Características](#características)
- [Cómo Funciona](#cómo-funciona)
- [Modelo de Seguridad](#modelo-de-seguridad)
- [Requisitos Previos](#requisitos-previos)
- [Inicio Rápido](#inicio-rápido)
- [Uso](#uso)
- [Configuración](#configuración)
- [Herramientas Expuestas por MCP](#herramientas-expuestas-por-mcp)
- [Estructura del Proyecto](#estructura-del-proyecto)
- [Pruebas](#pruebas)
- [Licencia](#licencia)

---

## Características

- **CLI Interactiva en Tiempo Real**: Renderiza las respuestas del modelo fragmento a fragmento en Markdown con colores ANSI (encabezados, listas, bloques de código con resaltado de sintaxis y tablas), ocultando automáticamente los bloques JSON internos de llamadas a herramientas.
- **Ejecución de Shell Multiplataforma sobre MCP**: Se adapta automáticamente a PowerShell (`powershell.exe` con salida UTF-8) en Windows y `/bin/bash` (o `/bin/sh`) en Linux/macOS, con soporte para cambiar el shell y configurar tiempos de espera por comando (por defecto `30s`, máximo `300s`).
- **Directorio de Sesión con Estado**: Rastrea los cambios de directorio de trabajo entre turnos mediante `terminal/cd` y `terminal/cwd`.
- **Soporte Flexible de LLM**: Usa Google Gemini (`gemini-3.5-flash-lite`) por defecto y admite cualquier endpoint compatible con OpenAI mediante `agent.api_url`.
- **Modo Dual CLI y HTTP + SSE**: Úsalo de forma interactiva en la terminal, ejecuta consultas puntuales desde la CLI o expón la acción `chat` por HTTP con actualizaciones de tokens en vivo mediante Server-Sent Events (SSE).
- **Memoria de Conversación y Habilidades Personalizadas**: Guarda el historial de turnos en `.agent_history.json` y admite un archivo Markdown opcional (`agent.skill_file`) para añadir directrices especializadas al prompt del sistema.
- **Seguridad en Profundidad**: Combina clasificación determinista de comandos de solo lectura, advertencias de alto riesgo, aprobación interactiva `[y/N]`, revisión semántica opcional con TypeSafe JEV y operaciones de archivos confinadas al espacio de trabajo.

---

## Cómo Funciona

```mermaid
flowchart LR
    User["Usuario (CLI / HTTP + SSE)"] --> Agent["Agente SmartTerminal\n(Streaming LLM + Renderizador Markdown)"]
    Agent --> Gate{"Puerta de Seguridad\n(Clasificador Solo Lectura +\nTypeSafe JEV Opcional)"}
    Gate -- "Solo lectura" --> MCP["SmartTerminalServer\n(Servidor MCP)"]
    Gate -- "Modificación / Alto riesgo" --> Prompt["Aprobación Interactiva [y/N]"]
    Prompt -- "Aprobado" --> MCP
    MCP --> Tool["TerminalTool\n(PowerShell / Bash)"]
    Tool --> OS["Sistema Operativo"]
```

---

## Modelo de Seguridad

La salida del modelo siempre se trata como entrada no confiable. SmartTerminal aplica múltiples capas independientes de protección:

| Capa | Protección |
|---|---|
| **Base Determinista de Solo Lectura** | `terminal/execute` se ejecuta sin confirmación **únicamente** cuando el comando es demostrablemente de solo lectura (`TerminalTool.isReadOnlyCommand`). Cualquier encadenamiento (`;`, `&&`, `\|\|`, `&`), redirección (`>`, `<`), subshell (`$(...)`, comillas invertidas), bloque de script (`{ ... }`), script multilínea o comando que modifique estado requiere automáticamente aprobación `[y/N]`. |
| **Advertencias de Alto Riesgo** | Los patrones destructivos (como `rm -rf`, `Remove-Item -Recurse -Force`, `del /s`, `shutdown`, `format`, `sudo`, `curl \| sh`) muestran una advertencia roja en negrita **`[HIGH RISK COMMAND]`** antes de solicitar confirmación. |
| **Revisión Semántica TypeSafe JEV** | Cuando `TYPESAFE_API_KEY` está configurada, el modelo TypeSafe JEV realiza una revisión semántica adicional de los comandos de solo lectura antes de ejecutarlos. También puedes exigir confirmación para *todos* los comandos añadiendo `terminal/execute` a `typesafe.routing.confirm-actions`. |
| **Sin Aprobador, Sin Efectos Secundarios** | Fuera de la terminal interactiva (por ejemplo, en modo puntual `--message` o en la acción HTTP `chat`), no hay un humano que apruebe solicitudes, por lo que se rechazan los comandos que modifican el estado y las escrituras de archivos. |
| **Operaciones de Archivos Confinadas** | Las acciones `read` y `write` del agente están restringidas a `agent.workspace` (por defecto, el directorio de trabajo actual), bloqueando `application.properties`, `.agent_history.json`, recorridos `..` y enlaces simbólicos que salgan del directorio raíz. |

---

## Requisitos Previos

- **Java 17** o superior
- **Maven 3.6+** (o el wrapper incluido `./mvnw` / `mvnw.cmd`)
- Una clave API de **Google Gemini** (o una clave y endpoint compatible con **OpenAI**)

---

## Inicio Rápido

### 1. Clonar y Compilar

```bash
git clone https://github.com/tinystruct/tinystruct-smart-terminal.git
cd tinystruct-smart-terminal
./mvnw package          # compila, ejecuta pruebas y copia dependencias en lib/
```

*(En Windows PowerShell, usa `.\mvnw.cmd package`.)*

### 2. Configurar la Clave API y Ejecutar

**Windows (PowerShell):**

```powershell
$env:GEMINI_API_KEY = "tu-clave-api"
.\bin\dispatcher.cmd chat
```

**Linux / macOS:**

```bash
export GEMINI_API_KEY="tu-clave-api"
bin/dispatcher chat
```

### 3. Prueba Algunos Ejemplos

- `¿Qué sistema operativo y shell estoy usando, y qué hay en el directorio actual?`
- `Muéstrame los 5 procesos que consumen más memoria`
- `Encuentra todos los archivos .log mayores de 10MB en esta carpeta`
- `Crea una carpeta llamada demo y pon dentro un archivo hello.txt` *(solicita aprobación `[y/N]`)*

---

## Uso

### Sesión CLI Interactiva

```bash
bin/dispatcher chat        # Linux / macOS
bin\dispatcher.cmd chat    # Windows
```

Comandos integrados de la sesión:
- `clear` — restablece el historial de conversación (`.agent_history.json`).
- `exit` o `quit` — cierra la sesión.

### Modo de Mensaje Único (One-Shot)

```bash
bin/dispatcher chat --message "Lista los archivos del directorio actual"
```

Muestra la respuesta formateada y finaliza de inmediato. Como no puede solicitar aprobación interactiva, solo se permiten comandos de solo lectura.

### Modo HTTP + SSE

Sirve SmartTerminal por HTTP usando el servidor integrado de tinystruct:

```bash
bin/dispatcher start --import org.tinystruct.system.HttpServer --import org.tinystruct.app.SmartTerminal
```

Invoca la acción `chat` por HTTP (`?q=chat&message=...`): los tokens en vivo se envían mediante Server-Sent Events (SSE) y la respuesta final devuelve Markdown sin procesar. Al igual que en el modo puntual, los comandos que modifican el estado se rechazan sin aprobador interactivo.

### Modo Servidor MCP Independiente

Despliega únicamente el servidor de terminal MCP para que otros clientes MCP externos puedan conectarse:

```bash
bin/dispatcher start --import org.tinystruct.system.HttpServer --import org.tinystruct.app.SmartTerminalServer
```

---

## Configuración

Todos los ajustes residen en [`src/main/resources/application.properties`](src/main/resources/application.properties). Los valores con formato `$_NAME` se leen automáticamente de la variable de entorno `NAME`.

```properties
# LLM
agent.api_key=$_GEMINI_API_KEY
agent.model=gemini-3.5-flash-lite
# agent.api_url=...                   # endpoint compatible con OpenAI; por defecto Gemini
# agent.workspace=.                   # directorio raíz para acciones read/write
# agent.skill_file=path/to/SKILL.md   # archivo Markdown opcional añadido al prompt del sistema

# Ejecución de terminal
terminal.shell=                       # shell personalizado opcional (ej. pwsh, /bin/zsh)
terminal.timeout.seconds=30           # tiempo de espera por defecto en segundos (máx. 300)

# Servidor MCP interno (cambia el token en producción)
mcp.server.url=http://localhost:8080/
mcp.auth.token=123456

# Reglas de aprobación (TypeSafe / JEV)
typesafe.routing.confirm-actions=     # añade terminal/execute para confirmar CADA comando
typesafe.api-key=$_TYPESAFE_API_KEY   # revisión semántica opcional para comandos de solo lectura
```

| Propiedad | Por defecto | Descripción |
|---|---|---|
| `agent.api_key` | `$_GEMINI_API_KEY` | Clave API de Gemini o de tu proveedor compatible con OpenAI. |
| `agent.model` | `gemini-3.5-flash-lite` | Identificador del modelo enviado a la API del LLM. |
| `agent.api_url` | *(vacío — Gemini)* | URL personalizada de Chat Completions compatible con OpenAI. |
| `agent.workspace` | `.` | Directorio raíz que confina las acciones de archivo `read` y `write`. |
| `agent.skill_file` | *(vacío)* | Ruta a un archivo Markdown inyectado en el prompt del sistema. |
| `terminal.shell` | *(predeterminado del SO)* | Ejecutable de shell personalizado (`pwsh`, `/bin/zsh`, `cmd.exe`, etc.). |
| `terminal.timeout.seconds` | `30` | Tiempo de espera predeterminado por comando en segundos (máximo `300`). |
| `mcp.server.url` | `http://localhost:8080/` | URL del servidor MCP embebido o remoto. |
| `mcp.auth.token` | `123456` | Token Bearer para autenticación MCP (**cámbialo en producción**). |
| `typesafe.api-key` | `$_TYPESAFE_API_KEY` | Clave API opcional de TypeSafe JEV para revisión semántica. |
| `typesafe.routing.confirm-actions` | *(vacío)* | Lista separada por comas de acciones que siempre requieren confirmación (ej. `terminal/execute`). |

---

## Herramientas Expuestas por MCP

| Herramienta | Parámetros | Propósito |
|---|---|---|
| `terminal/info` | *(ninguno)* | Devuelve SO, arquitectura, nombre de host, usuario, shell predeterminado y directorio actual. |
| `terminal/cwd` | *(ninguno)* | Devuelve el directorio de trabajo actual de la sesión. |
| `terminal/cd` | `path` *(obligatorio)* | Cambia el directorio de trabajo de la sesión. |
| `terminal/execute` | `command` *(obligatorio)*, `cwd`, `timeout` | Ejecuta un comando de shell con directorio y tiempo de espera opcionales (por defecto `30s`, máx. `300s`). |

---

## Estructura del Proyecto

```text
tinystruct-smart-terminal/
├── src/main/java/org/tinystruct/app/
│   ├── SmartTerminal.java            # CLI interactiva, agente HTTP/SSE, streaming LLM, renderizador Markdown y puerta de aprobación
│   ├── SmartTerminalServer.java      # Servidor MCP que registra las herramientas de terminal
│   └── tools/
│       └── TerminalTool.java         # Herramientas shell MCP, ejecutor multiplataforma, clasificadores de solo lectura y alto riesgo
├── src/main/resources/
│   └── application.properties        # Configuración del agente, terminal, MCP y TypeSafe
├── src/test/java/org/tinystruct/app/
│   ├── CompletionTest.java           # Pruebas de autocompletado
│   ├── StreamRendererTest.java       # Pruebas de Markdown en streaming y supresión de llamadas a herramientas
│   └── tools/
│       └── TerminalToolSafetyTest.java  # Pruebas de clasificadores de solo lectura y alto riesgo
└── static/
    └── banner.png                    # Banner del proyecto
```

---

## Pruebas

Ejecuta la suite de pruebas JUnit 5 con Maven:

```bash
./mvnw test       # Linux / macOS
.\mvnw.cmd test   # Windows
```

---

## Licencia

Distribuido bajo la licencia **Apache License 2.0**. Consulta [LICENSE](LICENSE) para más detalles.

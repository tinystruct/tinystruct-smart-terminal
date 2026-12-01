<div align="center">

# SmartTerminal — Agent Système en Langage Naturel

**Pilotez votre ordinateur en langage naturel via des outils shell MCP, propulsé par [tinystruct](https://github.com/tinystruct/tinystruct).**

[![Java](https://img.shields.io/badge/Java-17%2B-orange?logo=openjdk)](https://openjdk.org/)
[![tinystruct](https://img.shields.io/badge/tinystruct-1.7.40-blue)](https://github.com/tinystruct/tinystruct)
[![MCP](https://img.shields.io/badge/Protocol-MCP-purple)](https://modelcontextprotocol.io/)
[![License](https://img.shields.io/badge/License-Apache%202.0-green)](LICENSE)

[English](README.md) | [简体中文](README.zh-CN.md) | [日本語](README.ja.md) | [한국어](README.ko.md) | [Español](README.es.md) | **Français** | [Deutsch](README.de.md)

![SmartTerminal Banner](static/banner.png)

</div>

---

**SmartTerminal** est un agent de terminal IA construit sur le framework Java [tinystruct](https://github.com/tinystruct/tinystruct) (`1.7.40`), inspiré de [SmartDBA](https://github.com/tinystruct/tinystruct-smart-dba). Demandez à votre ordinateur d'effectuer vos tâches quotidiennes en langage naturel — *« affiche les 5 processus qui consomment le plus de mémoire »*, *« trouve tous les fichiers `.log` de plus de 10 Mo »* ou *« vérifie git status et les derniers commits »* — et SmartTerminal traduit votre demande en commandes shell adaptées à votre système d'exploitation, les exécute via des outils de terminal [Model Context Protocol (MCP)](https://modelcontextprotocol.io/) et diffuse les résultats en direct sous forme de Markdown coloré ANSI dans votre terminal.

---

## Table des Matières

- [Fonctionnalités](#fonctionnalités)
- [Fonctionnement](#fonctionnement)
- [Modèle de Sécurité](#modèle-de-sécurité)
- [Prérequis](#prérequis)
- [Démarrage Rapide](#démarrage-rapide)
- [Utilisation](#utilisation)
- [Configuration](#configuration)
- [Outils Exposés via MCP](#outils-exposés-via-mcp)
- [Structure du Projet](#structure-du-projet)
- [Tests](#tests)
- [Licence](#licence)

---

## Fonctionnalités

- **CLI Interactive en Streaming** : Affiche les réponses du modèle en direct, morceau par morceau, en Markdown coloré ANSI (titres, listes, blocs de code colorés et tableaux) tout en masquant les blocs JSON internes d'appels d'outils.
- **Exécution Shell Multiplateforme via MCP** : S'adapte automatiquement à PowerShell (`powershell.exe` avec sortie UTF-8) sous Windows et `/bin/bash` (ou `/bin/sh`) sous Linux/macOS, avec surcharge du shell et délai d'expiration par commande configurables (`30s` par défaut, `300s` max).
- **Répertoire de Session Persistant** : Suit les changements de répertoire de travail au fil des tours grâce à `terminal/cd` et `terminal/cwd`.
- **Prise en Charge Flexible des LLM** : Utilise Google Gemini (`gemini-3.5-flash-lite`) par défaut et prend en charge tout endpoint compatible OpenAI via `agent.api_url`.
- **Double Mode CLI et HTTP + SSE** : Utilisez-le en mode interactif, en commande ponctuelle (one-shot), ou exposez l'action `chat` en HTTP avec diffusion des tokens en direct via Server-Sent Events (SSE).
- **Mémoire de Conversation et Compétences Personnalisées** : Conserve l'historique dans `.agent_history.json` et accepte un fichier Markdown optionnel (`agent.skill_file`) pour enrichir le prompt système.
- **Sécurité en Profondeur** : Associe un classificateur déterministe en lecture seule, des alertes de haut risque, une confirmation interactive `[y/N]`, une revue sémantique optionnelle TypeSafe JEV et un confinement strict des opérations fichiers.

---

## Fonctionnement

```mermaid
flowchart LR
    User["Utilisateur (CLI / HTTP + SSE)"] --> Agent["Agent SmartTerminal\n(Streaming LLM + Rendu Markdown)"]
    Agent --> Gate{"Garde de Sécurité\n(Classificateur Lecture Seule +\nTypeSafe JEV Optionnel)"}
    Gate -- "Lecture seule" --> MCP["SmartTerminalServer\n(Serveur MCP)"]
    Gate -- "Modification / Haut risque" --> Prompt["Approbation Interactive [y/N]"]
    Prompt -- "Approuvé" --> MCP
    MCP --> Tool["TerminalTool\n(PowerShell / Bash)"]
    Tool --> OS["Système d'Exploitation"]
```

---

## Modèle de Sécurité

La sortie du modèle est toujours considérée comme une entrée non fiable. SmartTerminal applique plusieurs protections indépendantes :

| Couche | Protection |
|---|---|
| **Socle Déterministe Lecture Seule** | `terminal/execute` s'exécute sans confirmation **uniquement** lorsque la commande est formellement reconnue en lecture seule (`TerminalTool.isReadOnlyCommand`). Tout chaînage (`;`, `&&`, `\|\|`, `&`), redirection (`>`, `<`), sous-shell (`$(...)`, backticks), bloc de script (`{ ... }`), script multiligne ou commande modificatrice déclenche automatiquement une confirmation `[y/N]`. |
| **Alertes Haut Risque** | Les motifs destructeurs (tels que `rm -rf`, `Remove-Item -Recurse -Force`, `del /s`, `shutdown`, `format`, `sudo`, `curl \| sh`) affichent un avertissement rouge gras **`[HIGH RISK COMMAND]`** avant de demander confirmation. |
| **Revue Sémantique TypeSafe JEV** | Lorsque `TYPESAFE_API_KEY` est définie, le modèle TypeSafe JEV effectue une seconde vérification sémantique des commandes en lecture seule avant exécution. Vous pouvez aussi exiger une confirmation pour *chaque* commande en ajoutant `terminal/execute` à `typesafe.routing.confirm-actions`. |
| **Pas d'Approbateur, Aucun Effet de Bord** | Hors du terminal interactif (mode ponctuel `--message` ou action HTTP `chat`), aucun humain ne peut valider les invites : les commandes modificatrices et écritures de fichiers sont donc refusées. |
| **Opérations Fichiers Confinées** | Les actions `read` et `write` de l'agent sont limitées à `agent.workspace` (par défaut le répertoire courant), bloquant `application.properties`, `.agent_history.json`, les traversées `..` et les liens symboliques sortant de la racine. |

---

## Prérequis

- **Java 17** ou supérieur
- **Maven 3.6+** (ou le wrapper fourni `./mvnw` / `mvnw.cmd`)
- Une clé API **Google Gemini** (ou une clé et un endpoint compatibles **OpenAI**)

---

## Démarrage Rapide

### 1. Cloner et Compiler

```bash
git clone https://github.com/tinystruct/tinystruct-smart-terminal.git
cd tinystruct-smart-terminal
./mvnw package          # compile, lance les tests et copie les dépendances dans lib/
```

*(Sous Windows PowerShell, utilisez `.\mvnw.cmd package`.)*

### 2. Configurer Votre Clé API et Lancer

**Windows (PowerShell) :**

```powershell
$env:GEMINI_API_KEY = "votre-cle-api"
.\bin\dispatcher.cmd chat
```

**Linux / macOS :**

```bash
export GEMINI_API_KEY="votre-cle-api"
bin/dispatcher chat
```

### 3. Quelques Exemples de Requêtes

- `Quel OS et quel shell est-ce que j'utilise, et que contient le répertoire courant ?`
- `Affiche les 5 processus qui utilisent le plus de mémoire`
- `Trouve tous les fichiers .log de plus de 10 Mo dans ce dossier`
- `Crée un dossier demo et place un fichier hello.txt à l'intérieur` *(demande une confirmation `[y/N]`)*

---

## Utilisation

### Session CLI Interactive

```bash
bin/dispatcher chat        # Linux / macOS
bin\dispatcher.cmd chat    # Windows
```

Commandes intégrées de session :
- `clear` — réinitialise l'historique de conversation (`.agent_history.json`).
- `exit` ou `quit` — quitte la session.

### Mode Message Unique (One-Shot)

```bash
bin/dispatcher chat --message "Liste les fichiers du répertoire courant"
```

Affiche la réponse formatée et quitte immédiatement. Sans approbation interactive possible, seules les commandes en lecture seule sont autorisées.

### Mode HTTP + SSE

Servez SmartTerminal via le serveur HTTP intégré de tinystruct :

```bash
bin/dispatcher start --import org.tinystruct.system.HttpServer --import org.tinystruct.app.SmartTerminal
```

Appelez l'action `chat` en HTTP (`?q=chat&message=...`) : les tokens sont diffusés en direct via Server-Sent Events (SSE) et la réponse finale renvoie le Markdown brut. Comme en mode ponctuel, les commandes modificatrices sont refusées sans approbateur interactif.

### Mode Serveur MCP Autonome

Déployez uniquement le serveur MCP de terminal afin que des clients MCP externes puissent s'y connecter :

```bash
bin/dispatcher start --import org.tinystruct.system.HttpServer --import org.tinystruct.app.SmartTerminalServer
```

---

## Configuration

Tous les paramètres se trouvent dans [`src/main/resources/application.properties`](src/main/resources/application.properties). Les valeurs notées `$_NAME` sont résolues automatiquement depuis la variable d'environnement `NAME`.

```properties
# LLM
agent.api_key=$_GEMINI_API_KEY
agent.model=gemini-3.5-flash-lite
# agent.api_url=...                   # endpoint compatible OpenAI ; Gemini par défaut
# agent.workspace=.                   # répertoire racine pour les actions read/write
# agent.skill_file=path/to/SKILL.md   # fichier Markdown optionnel ajouté au prompt système

# Exécution du terminal
terminal.shell=                       # surcharge optionnelle du shell (ex. pwsh, /bin/zsh)
terminal.timeout.seconds=30           # délai d'expiration par défaut en secondes (max 300)

# Serveur MCP interne (changez le jeton en production)
mcp.server.url=http://localhost:8080/
mcp.auth.token=123456

# Règles d'approbation (TypeSafe / JEV)
typesafe.routing.confirm-actions=     # ajoutez terminal/execute pour confirmer CHAQUE commande
typesafe.api-key=$_TYPESAFE_API_KEY   # revue sémantique optionnelle des commandes en lecture seule
```

| Propriété | Défaut | Description |
|---|---|---|
| `agent.api_key` | `$_GEMINI_API_KEY` | Clé API Gemini ou de votre fournisseur compatible OpenAI. |
| `agent.model` | `gemini-3.5-flash-lite` | Identifiant du modèle envoyé à l'API LLM. |
| `agent.api_url` | *(vide — Gemini)* | URL personnalisée Chat Completions compatible OpenAI. |
| `agent.workspace` | `.` | Répertoire racine confinant les actions fichiers `read` et `write`. |
| `agent.skill_file` | *(vide)* | Chemin vers un fichier Markdown injecté dans le prompt système. |
| `terminal.shell` | *(défaut de l'OS)* | Exécutable shell personnalisé (`pwsh`, `/bin/zsh`, `cmd.exe`, etc.). |
| `terminal.timeout.seconds` | `30` | Délai d'expiration par défaut par commande en secondes (plafonné à `300`). |
| `mcp.server.url` | `http://localhost:8080/` | URL du serveur MCP intégré ou distant. |
| `mcp.auth.token` | `123456` | Jeton Bearer d'authentification MCP (**à modifier en production**). |
| `typesafe.api-key` | `$_TYPESAFE_API_KEY` | Clé API TypeSafe JEV optionnelle pour la revue sémantique. |
| `typesafe.routing.confirm-actions` | *(vide)* | Liste séparée par des virgules des actions nécessitant toujours confirmation (ex. `terminal/execute`). |

---

## Outils Exposés via MCP

| Outil | Paramètres | Rôle |
|---|---|---|
| `terminal/info` | *(aucun)* | Retourne l'OS, l'architecture, le nom d'hôte, l'utilisateur, le shell par défaut et le répertoire courant. |
| `terminal/cwd` | *(aucun)* | Retourne le répertoire de travail courant de la session. |
| `terminal/cd` | `path` *(requis)* | Modifie le répertoire de travail de la session. |
| `terminal/execute` | `command` *(requis)*, `cwd`, `timeout` | Exécute une commande shell avec répertoire et délai d'expiration optionnels (`30s` par défaut, `300s` max). |

---

## Structure du Projet

```text
tinystruct-smart-terminal/
├── src/main/java/org/tinystruct/app/
│   ├── SmartTerminal.java            # CLI interactive, agent HTTP/SSE, streaming LLM, rendu Markdown, garde d'approbation
│   ├── SmartTerminalServer.java      # Serveur MCP enregistrant les outils de terminal
│   └── tools/
│       └── TerminalTool.java         # Outils shell MCP, exécuteur multiplateforme, classificateurs lecture seule et haut risque
├── src/main/resources/
│   └── application.properties        # Configuration de l'agent, du terminal, de MCP et de TypeSafe
├── src/test/java/org/tinystruct/app/
│   ├── CompletionTest.java           # Tests d'autocomplétion
│   ├── StreamRendererTest.java       # Tests de rendu Markdown en streaming et masquage des appels d'outils
│   └── tools/
│       └── TerminalToolSafetyTest.java  # Tests des classificateurs lecture seule et haut risque
└── static/
    └── banner.png                    # Bannière du projet
```

---

## Tests

Exécutez la suite de tests JUnit 5 avec Maven :

```bash
./mvnw test       # Linux / macOS
.\mvnw.cmd test   # Windows
```

---

## Licence

Sous licence **Apache License 2.0**. Voir [LICENSE](LICENSE) pour plus d'informations.

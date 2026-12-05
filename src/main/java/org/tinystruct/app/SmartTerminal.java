package org.tinystruct.app;

import org.tinystruct.AbstractApplication;
import org.tinystruct.ApplicationContext;
import org.tinystruct.ApplicationException;
import org.tinystruct.app.tools.TerminalTool;
import org.tinystruct.data.component.Builder;
import org.tinystruct.data.component.Builders;
import org.tinystruct.http.SSEPushManager;
import org.tinystruct.mcp.MCPClient;
import org.tinystruct.mcp.MCPSpecification;
import org.tinystruct.net.URLRequest;
import org.tinystruct.net.URLResponse;
import org.tinystruct.net.handlers.HTTPHandler;
import org.tinystruct.system.ApplicationManager;
import org.tinystruct.system.Dispatcher;
import org.tinystruct.system.annotation.Action;
import org.tinystruct.system.annotation.Argument;
import org.tinystruct.typesafe.client.HttpTypesafeClient;
import org.tinystruct.typesafe.client.RoutingRequest;
import org.tinystruct.typesafe.client.RoutingResult;
import org.tinystruct.typesafe.core.config.RoutingSettings;
import org.tinystruct.typesafe.core.config.TypesafeConfig;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * SmartTerminal — AI terminal agent that lets users operate their computer
 * using natural language over MCP shell tools.
 */
public class SmartTerminal extends AbstractApplication {
    private static final Logger logger = Logger.getLogger(SmartTerminal.class.getName());
    private static final String DEFAULT_MODEL = "gemini-3.5-flash-lite";
    private static final String GEMINI_MODELS_URL = "https://generativelanguage.googleapis.com/v1beta/models/";
    private String apiKey;
    private String apiUrl;
    private String model;
    private String skill;
    /** Root that the model-driven read/write actions are confined to. */
    private java.nio.file.Path workspace = java.nio.file.Paths.get(".").toAbsolutePath().normalize();
    private ExecutionSecurityManager security;
    private RoutingSettings routingSettings;
    private MCPClient mcpClient;
    private static final String HISTORY_FILE = ".agent_history.json";
    /** Cap on file content fed back to the model, so one large file can't flood the context window. */
    private static final int MAX_READ_CHARS = 20000;
    /** Maximum automatic retries when the model emits malformed tool-call JSON in a single turn. */
    static final int MAX_PARSE_RETRIES = 2;
    /** Safety cap on consecutive tool-call rounds in a single user turn. */
    private static final int MAX_ACTION_ROUNDS = 10;

    // ANSI Color codes
    private static final String RESET = "\u001b[0m";
    private static final String BOLD = "\u001b[1m";
    private static final String RED = "\u001b[31m";
    private static final String GREEN = "\u001b[32m";
    private static final String YELLOW = "\u001b[33m";
    private static final String BLUE = "\u001b[34m";
    private static final String MAGENTA = "\u001b[35m";
    private static final String CYAN = "\u001b[36m";
    private static final String WHITE = "\u001b[37m";

    private static final String KEYWORD = MAGENTA;
    private static final String STRING = GREEN;
    private static final String COMMENT = CYAN;
    private static final String NUMBER = YELLOW;

    private String buildSystemPrompt() {
        String osName = System.getProperty("os.name", "unknown");
        String osArch = System.getProperty("os.arch", "unknown");
        boolean windows = TerminalTool.isWindows();
        String defaultShell = windows ? "PowerShell (powershell.exe)" : "POSIX shell (/bin/bash or /bin/sh)";
        String shellRules = windows
                ? "- You are running on Windows with PowerShell. Use PowerShell cmdlets (Get-ChildItem, Get-Process, Get-Content, Select-String, New-Item, etc.) or standard Windows commands.\n"
                  + "- Do NOT use Unix-only flags such as 'ls -la' or 'grep -rn'. Quote paths that contain spaces.\n"
                  + "- For read-only pipelines, keep commands simple without script blocks '{ ... }' when possible so they can run without extra confirmation.\n"
                : "- You are running on " + osName + " with " + defaultShell + ". Use standard POSIX/bash commands.\n"
                  + "- Quote paths that contain spaces.\n";

        return "You are SmartTerminal, an AI assistant that helps users operate their computer using natural language.\n" +
                "Environment: OS=" + osName + " (" + osArch + "), Shell=" + defaultShell + ", Initial directory=" + workspace + "\n\n" +
                "You have access to the following MCP terminal tools:\n" +
                "- terminal/info: get OS, architecture, shell, user, hostname, and current working directory\n" +
                "- terminal/cwd: get the current working directory\n" +
                "- terminal/cd: requires param 'path' (change the session working directory)\n" +
                "- terminal/execute: requires param 'command', optional 'cwd' and 'timeout' (seconds, default 30, max 300)\n\n" +
                "SHELL EXECUTION RULES (important):\n" +
                shellRules +
                "- Always use non-interactive commands (never launch interactive editors or pagers such as vim, nano, less, or top without batch flags).\n" +
                "- Prefer focused, minimal commands. For destructive or state-changing actions, briefly explain what the command will do before calling it.\n" +
                "- Present structured results cleanly (for example, Markdown tables or concise summaries).\n\n" +
                "To use these tools, you MUST output a JSON block at the end of your response in this format:\n" +
                "```json\n" +
                "[\n" +
                "  {\"action\": \"mcp\", \"tool\": \"terminal/execute\", \"params\": {\"command\": \"...\"}}\n" +
                "]\n" +
                "```\n" +
                "The JSON block MUST be strictly valid JSON: escape any double quotes inside string values as \\\" (or prefer single quotes inside PowerShell commands).\n" +
                "You can also use 'read' and 'write' actions with 'path' and 'content' for workspace file operations. Be concise and precise.";
    }

    @Override
    public void init() {
        this.setTemplateRequired(false);
        this.apiKey = this.getConfiguration().get("agent.api_key");
        this.apiUrl = this.getConfiguration().get("agent.api_url");
        this.model = this.getConfiguration().get("agent.model");
        if (this.model == null || this.model.isEmpty()) {
            this.model = DEFAULT_MODEL;
        }
        if (this.apiUrl == null || this.apiUrl.isEmpty()) {
            String geminiModel = this.model.toLowerCase().contains("gemini") ? this.model : DEFAULT_MODEL;
            this.apiUrl = GEMINI_MODELS_URL + geminiModel + ":generateContent";
        }

        String workspaceDir = this.getConfiguration().get("agent.workspace");
        this.workspace = java.nio.file.Paths.get(workspaceDir == null || workspaceDir.isBlank() ? "." : workspaceDir)
                .toAbsolutePath().normalize();
        this.security = new ExecutionSecurityManager(this.workspace);

        // Read TypeSafe routing settings (confirm-actions list, confidence thresholds, model)
        this.routingSettings = RoutingSettings.from(this.getConfiguration());

        ApplicationManager.install(new Dispatcher());
        ApplicationManager.install(new SmartTerminalServer());
        Thread thread = new Thread(() -> {
            try {
                ApplicationManager.call("start", new ApplicationContext(), Action.Mode.CLI);
            } catch (ApplicationException e) {
                logger.log(Level.WARNING, "Error starting SmartTerminal", e);
                throw new RuntimeException(e);
            }
        });
        thread.start();

        String skillFile = this.getConfiguration().get("agent.skill_file");
        if (skillFile != null && !skillFile.isEmpty()) {
            try {
                java.nio.file.Path path = java.nio.file.Paths.get(skillFile);
                if (java.nio.file.Files.exists(path)) {
                    this.skill = java.nio.file.Files.readString(path);
                }
            } catch (Exception e) {
                logger.warning("Could not load skill file: " + e.getMessage());
            }
        }

        // Connect to the MCP server that SmartTerminalServer exposes.
        // The client connects lazily on first use because the HTTP server
        // starts on a background thread after init() returns.
        String mcpUrl = this.getConfiguration().get("mcp.server.url");
        if (mcpUrl == null || mcpUrl.isEmpty()) {
            mcpUrl = "http://localhost:8080/";
        }
        String mcpToken = this.getConfiguration().get("mcp.auth.token");
        this.mcpClient = new MCPClient(mcpUrl, mcpToken);
    }

    @Override
    public String version() {
        return "1.0.0";
    }

    @Action(value = "chat", description = "Chat with the terminal agent", options = {
            @Argument(key = "message", description = "Message to the agent")
    })
    public String chat() throws ApplicationException {
        String message = "";
        if (getContext().getAttribute("--message") != null) {
            message = getContext().getAttribute("--message").toString();
        }

        if (message.isEmpty()) {
            return "Error: No message provided. Use --message \"your message\".";
        }

        // HTTP/API callers get raw markdown back; live token deltas are still
        // pushed over SSE (see push() / SSEPushManager) for streaming UIs.
        return internalChat(message, false);
    }

    private static final String DIM = "\u001b[2m";
    private static final int PANEL_WIDTH = 66;

    /** Pads or truncates plain text to exactly {@code width} characters. */
    private static String fit(String text, int width) {
        if (text == null) text = "";
        if (text.length() > width) return text.substring(0, Math.max(0, width - 1)) + "…";
        return text + " ".repeat(width - text.length());
    }

    private static String shorten(String text, int max) {
        String single = text == null ? "" : text.replace('\n', ' ').replace('\r', ' ');
        return single.length() > max ? single.substring(0, max - 1) + "…" : single;
    }

    private void panelLine(String color, String plain, String styled) {
        int pad = Math.max(0, PANEL_WIDTH - 2 - plain.length());
        System.out.println(color + "│ " + RESET + styled + " ".repeat(pad) + color + " │" + RESET);
    }

    private void printBanner() {
        String bar = "─".repeat(PANEL_WIDTH);
        String title = "SmartTerminal";
        String subtitle = "Natural-language control of your computer";
        String keyState = (apiKey == null || apiKey.isEmpty()) ? "not configured" : "configured";

        System.out.println();
        System.out.println(CYAN + "╭" + bar + "╮" + RESET);
        panelLine(CYAN, title + "  v" + version(), BOLD + WHITE + title + RESET + DIM + "  v" + version() + RESET);
        panelLine(CYAN, subtitle, DIM + subtitle + RESET);
        System.out.println(CYAN + "├" + bar + "┤" + RESET);
        String[][] info = {
                {"Model    ", shorten(model, PANEL_WIDTH - 14)},
                {"Workspace", shorten(workspace.toString(), PANEL_WIDTH - 14)},
                {"API key  ", keyState}
        };
        for (String[] row : info) {
            String valueColor = row[0].startsWith("API") && keyState.equals("not configured") ? RED : WHITE;
            panelLine(CYAN, row[0] + "  " + row[1], DIM + row[0] + RESET + "  " + valueColor + row[1] + RESET);
        }
        System.out.println(CYAN + "╰" + bar + "╯" + RESET);
        System.out.println(DIM + "Try: \"show the 5 largest files here\"  ·  type " + RESET + BOLD + "help" + RESET
                + DIM + " for commands" + RESET + "\n");
    }

    private void printHelp() {
        System.out.println();
        System.out.println(BOLD + CYAN + "Commands" + RESET);
        String[][] cmds = {
                {"help", "Show this help"},
                {"clear", "Reset conversation history"},
                {"status", "Show model, workspace and session info"},
                {"exit | quit", "Leave SmartTerminal"}
        };
        for (String[] c : cmds) {
            System.out.println("  " + YELLOW + fit(c[0], 12) + RESET + DIM + c[1] + RESET);
        }
        System.out.println();
        System.out.println(BOLD + CYAN + "Tips" + RESET);
        System.out.println("  " + DIM + "• Describe what you want in plain language; the agent picks the commands." + RESET);
        System.out.println("  " + DIM + "• Commands that change anything ask for approval: answer y to run, N (default) to skip." + RESET);
        System.out.println("  " + DIM + "• Use --message \"...\" for a one-shot answer without the prompt." + RESET);
        System.out.println();
    }

    private void printStatus() {
        System.out.println();
        System.out.println(BOLD + CYAN + "Session" + RESET);
        System.out.println("  " + DIM + fit("Model", 11) + RESET + model);
        System.out.println("  " + DIM + fit("Workspace", 11) + RESET + workspace);
        System.out.println("  " + DIM + fit("OS", 11) + RESET + System.getProperty("os.name", "unknown"));
        System.out.println("  " + DIM + fit("Shell", 11) + RESET + (TerminalTool.isWindows() ? "PowerShell" : "POSIX shell"));
        System.out.println();
    }

    @Action(value = "chat", description = "Start an interactive terminal agent session", mode = Action.Mode.CLI)
    public void interactive() throws ApplicationException {
        try {
            // Wait a moment for the server startup output to finish
            Thread.sleep(1500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        // On the CLI this overload wins over chat(), so --message has to be honoured here:
        // answer once and exit instead of dropping into the interactive prompt.
        Object oneShot = getContext().getAttribute("--message");
        if (oneShot != null && !oneShot.toString().isBlank()) {
            try {
                internalChat(oneShot.toString().trim(), true);
                System.out.println();
            } catch (ApplicationException e) {
                System.out.println(RED + "Request failed: " + e.getMessage() + RESET);
                System.exit(1);
            }
            // The embedded HTTP/MCP server thread is not a daemon, so exit explicitly.
            System.exit(0);
        }

        printBanner();
        java.util.Scanner scanner = new java.util.Scanner(System.in, java.nio.charset.StandardCharsets.UTF_8);
        while (true) {
            System.out.print(BLUE + BOLD + "❯ You  " + RESET);
            if (!scanner.hasNextLine()) break;
            String input = scanner.nextLine().trim();
            String command = input.startsWith("/") ? input.substring(1) : input;
            if (command.equalsIgnoreCase("exit") || command.equalsIgnoreCase("quit")) {
                System.out.println(DIM + "Goodbye." + RESET);
                System.exit(0);
                break;
            }
            if (command.equalsIgnoreCase("clear")) {
                System.out.println(clear());
                continue;
            }
            if (command.equalsIgnoreCase("help") || command.equals("?")) {
                printHelp();
                continue;
            }
            if (command.equalsIgnoreCase("status")) {
                printStatus();
                continue;
            }
            if (input.isEmpty()) continue;

            System.out.print("\n" + GREEN + BOLD + "◆ Agent" + RESET + "\n");
            try {
                internalChat(input, true); // streams formatted markdown straight to stdout
            } catch (ApplicationException e) {
                System.out.println(RED + "✖ Request failed: " + e.getMessage() + RESET);
            }
            System.out.println(DIM + "─".repeat(PANEL_WIDTH + 2) + RESET + "\n");
        }
    }

    /**
     * Renders Markdown as ANSI-formatted text incrementally, chunk by chunk,
     * as it arrives from a streaming API response. Lines belonging to a
     * trailing ```json action block are buffered but never printed, since
     * that block is machine-readable tool-call instructions, not chat output.
     */
    final class StreamRenderer { // package-private so its buffering can be tested directly
        private final StringBuilder pending = new StringBuilder();
        private final java.util.List<String> tableBuffer = new java.util.ArrayList<>();
        private boolean inFence = false;
        private boolean fenceIsJson = false;
        private String fenceLang = "";
        private int codeLineNum = 0;
        private boolean rendered = false;
        private boolean suppressedToolCall = false;

        void feed(String delta) {
            pending.append(delta);
            int newlineIdx;
            while ((newlineIdx = pending.indexOf("\n")) != -1) {
                String line = pending.substring(0, newlineIdx);
                pending.delete(0, newlineIdx + 1);
                processLine(line);
            }
        }

        void finish() {
            if (pending.length() > 0) {
                processLine(pending.toString());
                pending.setLength(0);
            }
            flushTable();
            if (inFence && !fenceIsJson) {
                System.out.println(CYAN + "└──" + RESET);
            }
            inFence = false;
            fenceIsJson = false;
            System.out.flush();
        }

        boolean renderedNothing() {
            return !rendered;
        }

        boolean suppressedToolCall() {
            return suppressedToolCall;
        }

        private boolean looksLikeTableRow(String line) {
            String t = line.trim();
            return t.startsWith("|") && t.indexOf('|', 1) != -1;
        }

        private void processLine(String rawLine) {
            String line = rawLine.endsWith("\r") ? rawLine.substring(0, rawLine.length() - 1) : rawLine;
            String trimmed = line.trim();

            if (trimmed.startsWith("```")) {
                flushTable();
                if (!inFence) {
                    inFence = true;
                    fenceLang = trimmed.substring(3).trim().toLowerCase();
                    fenceIsJson = fenceLang.equals("json");
                    codeLineNum = 0;
                    if (!fenceIsJson) {
                        System.out.println(CYAN + "┌─ " + (fenceLang.isEmpty() ? "code" : fenceLang) + " " + RESET);
                        rendered = true;
                    }
                } else {
                    inFence = false;
                    if (!fenceIsJson) {
                        System.out.println(CYAN + "└──" + RESET);
                        rendered = true;
                    }
                    fenceIsJson = false;
                }
                return;
            }

            if (inFence) {
                if (fenceIsJson) {
                    suppressedToolCall = true;
                    return; // tool-call payload, not shown to the user
                }
                codeLineNum++;
                if (fenceLang.equals("java")) {
                    System.out.println(highlightJavaLine(line, codeLineNum));
                } else {
                    System.out.println(WHITE + line + RESET);
                }
                rendered = true;
                return;
            }

            if (looksLikeTableRow(line)) {
                tableBuffer.add(line);
                return;
            }
            flushTable();
            System.out.println(renderMarkdownLine(line));
            if (!line.isBlank()) rendered = true;
        }

        private void flushTable() {
            if (tableBuffer.isEmpty()) return;
            rendered = true;

            java.util.List<String[]> rows = new java.util.ArrayList<>();
            java.util.List<Boolean> separatorRow = new java.util.ArrayList<>();
            int maxCols = 0;
            for (String raw : tableBuffer) {
                String t = raw.trim().replaceAll("^\\|", "").replaceAll("\\|$", "");
                String[] cells = t.split("\\|");
                for (int i = 0; i < cells.length; i++) cells[i] = cells[i].trim();
                boolean isSep = true;
                for (String c : cells) {
                    if (!c.matches(":?-+:?")) { isSep = false; break; }
                }
                rows.add(cells);
                separatorRow.add(isSep);
                maxCols = Math.max(maxCols, cells.length);
            }
            tableBuffer.clear();
            if (maxCols == 0) return;

            int[] widths = new int[maxCols];
            for (int r = 0; r < rows.size(); r++) {
                if (separatorRow.get(r)) continue;
                String[] cells = rows.get(r);
                for (int c = 0; c < cells.length; c++) {
                    widths[c] = Math.max(widths[c], stripMarkdownMarkers(cells[c]).length());
                }
            }
            for (int c = 0; c < maxCols; c++) widths[c] = Math.max(widths[c], 3);

            System.out.println(CYAN + tableBorder(widths, "┌", "┬", "┐") + RESET);
            boolean headerDrawn = false;
            for (int r = 0; r < rows.size(); r++) {
                if (separatorRow.get(r)) {
                    System.out.println(CYAN + tableBorder(widths, "├", "┼", "┤") + RESET);
                    headerDrawn = true;
                    continue;
                }
                printTableRow(rows.get(r), widths, r == 0 && !headerDrawn);
            }
            System.out.println(CYAN + tableBorder(widths, "└", "┴", "┘") + RESET);
        }

        private String tableBorder(int[] widths, String left, String mid, String right) {
            StringBuilder sb = new StringBuilder(left);
            for (int c = 0; c < widths.length; c++) {
                sb.append("─".repeat(widths[c] + 2));
                sb.append(c < widths.length - 1 ? mid : right);
            }
            return sb.toString();
        }

        private void printTableRow(String[] cells, int[] widths, boolean isHeader) {
            StringBuilder line = new StringBuilder(CYAN + "│" + RESET);
            for (int c = 0; c < widths.length; c++) {
                String content = c < cells.length ? cells[c] : "";
                int plainLen = stripMarkdownMarkers(content).length();
                String rendered = isHeader ? BOLD + content + RESET : applyInlineEmphasis(content);
                int pad = Math.max(0, widths[c] - plainLen);
                line.append(" ").append(rendered).append(" ".repeat(pad)).append(" ").append(CYAN + "│" + RESET);
            }
            System.out.println(line);
        }
    }

    private String stripMarkdownMarkers(String s) {
        return s.replaceAll("[*_`]", "");
    }

    private String highlightJavaLine(String code, int lineNum) {
        String[] keywords = {"abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
                "const", "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally",
                "float", "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long",
                "native", "new", "package", "private", "protected", "public", "return", "short", "static",
                "strictfp", "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try",
                "void", "volatile", "while", "true", "false", "null"};

        String result = String.format(WHITE + "%3d: " + RESET, lineNum) + code;
        result = result.replaceAll("(\".*?\")", STRING + "$1" + RESET);
        for (String kw : keywords) {
            result = result.replaceAll("\\b" + kw + "\\b", KEYWORD + kw + RESET);
        }
        result = result.replaceAll("(//.*)", COMMENT + "$1" + RESET);
        result = result.replaceAll("\\b(\\d+)\\b", NUMBER + "$1" + RESET);
        return result;
    }

    private String renderMarkdownLine(String line) {
        if (line.trim().isEmpty()) return "";

        java.util.regex.Matcher hr = java.util.regex.Pattern.compile("^(-{3,}|\\*{3,}|_{3,})$").matcher(line.trim());
        if (hr.matches()) {
            return CYAN + "─".repeat(60) + RESET;
        }

        java.util.regex.Matcher header = java.util.regex.Pattern.compile("^(#{1,6})\\s+(.*)$").matcher(line);
        if (header.matches()) {
            int level = header.group(1).length();
            String text = applyInlineEmphasis(header.group(2));
            String color = level == 1 ? CYAN : level == 2 ? BLUE : MAGENTA;
            return BOLD + color + text + RESET;
        }

        java.util.regex.Matcher quote = java.util.regex.Pattern.compile("^>\\s?(.*)$").matcher(line);
        if (quote.matches()) {
            return CYAN + "│ " + RESET + applyInlineEmphasis(quote.group(1));
        }

        java.util.regex.Matcher bullet = java.util.regex.Pattern.compile("^(\\s*)[-*+]\\s+(.*)$").matcher(line);
        if (bullet.matches()) {
            return bullet.group(1) + YELLOW + "• " + RESET + applyInlineEmphasis(bullet.group(2));
        }

        java.util.regex.Matcher numbered = java.util.regex.Pattern.compile("^(\\s*)(\\d+)\\.\\s+(.*)$").matcher(line);
        if (numbered.matches()) {
            return numbered.group(1) + YELLOW + numbered.group(2) + ". " + RESET + applyInlineEmphasis(numbered.group(3));
        }

        return applyInlineEmphasis(line);
    }

    private String applyInlineEmphasis(String text) {
        java.util.List<String> codeSpans = new java.util.ArrayList<>();
        java.util.regex.Matcher codeMatcher = java.util.regex.Pattern.compile("`([^`]+)`").matcher(text);
        StringBuilder withPlaceholders = new StringBuilder();
        int last = 0;
        while (codeMatcher.find()) {
            withPlaceholders.append(text, last, codeMatcher.start());
            withPlaceholders.append("\u0000").append(codeSpans.size()).append("\u0000");
            codeSpans.add(codeMatcher.group(1));
            last = codeMatcher.end();
        }
        withPlaceholders.append(text.substring(last));
        String result = withPlaceholders.toString();

        result = result.replaceAll("\\*\\*([^*]+)\\*\\*", BOLD + "$1" + RESET);
        result = result.replaceAll("__([^_]+)__", BOLD + "$1" + RESET);
        result = result.replaceAll("(?<![*\\w])\\*([^*]+)\\*(?!\\w)", "\u001b[3m$1" + RESET);
        result = result.replaceAll("(?<![_\\w])_([^_]+)_(?!\\w)", "\u001b[3m$1" + RESET);

        for (int i = 0; i < codeSpans.size(); i++) {
            result = result.replace("\u0000" + i + "\u0000", YELLOW + codeSpans.get(i) + RESET);
        }
        return result;
    }

    /**
     * The outcome of one streaming call: either what the model said, or why it said nothing.
     */
    record Completion(String text, String failure) { // package-private so it can be tested directly

        static Completion spoken(String text) {
            return new Completion(text == null ? "" : text, null);
        }

        static Completion failed(String reason) {
            return new Completion("", reason);
        }

        boolean failed() {
            return failure != null;
        }
    }

    private String internalChat(String message, boolean cli) throws ApplicationException {
        if (this.apiKey == null || this.apiKey.isEmpty()) {
            String err = "Error: API key not configured. Please set 'agent.api_key' in application.properties.";
            if (cli) System.out.print(RED + err + RESET);
            return err;
        }

        Builders history = loadHistory();

        if (message != null && !message.isEmpty()) {
            Builder userMsg = new Builder();
            userMsg.put("role", "user");
            userMsg.put("content", message);
            history.add(userMsg);
        }

        StringBuilder finalResponse = new StringBuilder();
        boolean hasActions = true;
        int rounds = 0;
        AtomicInteger parseRetries = new AtomicInteger(0);
        String sessionId = getContext() != null ? getContext().getId() : null;

        while (hasActions && rounds < MAX_ACTION_ROUNDS) {
            rounds++;
            boolean isGemini = this.apiUrl.contains("generativelanguage.googleapis.com");
            Builder payload = isGemini ? prepareGeminiPayload(history) : prepareOpenAIPayload(history);

            StreamRenderer renderer = cli ? new StreamRenderer() : null;
            Completion completion;
            try {
                completion = callApiStreaming(payload, isGemini, delta -> {
                    if (renderer != null) {
                        renderer.feed(delta);
                    }
                    if (sessionId != null) {
                        Builder chunkMsg = new Builder();
                        chunkMsg.put("status", "stream");
                        chunkMsg.put("delta", delta);
                        SSEPushManager.getInstance().push(sessionId, chunkMsg);
                    }
                });
            } finally {
                if (renderer != null) renderer.finish();
            }

            if (completion.failed()) {
                if (cli) System.out.println(RED + completion.failure() + RESET);
                appendTo(finalResponse, completion.failure());
                break;
            }

            String responseText = completion.text();

            Builder assistantMsg = new Builder();
            assistantMsg.put("role", "assistant");
            assistantMsg.put("content", responseText);
            history.add(assistantMsg);

            ActionOutcome outcome = processActions(responseText, history, cli, parseRetries);
            hasActions = outcome.shouldContinue();
            saveHistory(history);

            if (renderer != null && renderer.renderedNothing() && !outcome.handledActionBlock()) {
                announceBlankTurn(renderer);
            }

            appendTo(finalResponse, responseText.replaceAll("(?i)```json[\\s\\S]*?```", "").trim());

            if (hasActions && cli) {
                System.out.print(DIM + "… analysing results" + RESET + "\n");
            }
        }

        if (hasActions && rounds >= MAX_ACTION_ROUNDS && cli) {
            System.out.println(YELLOW + "⚠ Reached maximum tool rounds (" + MAX_ACTION_ROUNDS + ")." + RESET);
        }

        if (sessionId != null) {
            Builder doneMsg = new Builder();
            doneMsg.put("status", "done");
            SSEPushManager.getInstance().push(sessionId, doneMsg);
        }

        return finalResponse.toString();
    }

    private static void appendTo(StringBuilder reply, String paragraph) {
        if (paragraph == null || paragraph.isEmpty()) return;
        if (reply.length() > 0) reply.append("\n\n");
        reply.append(paragraph);
    }

    private static void announceBlankTurn(StreamRenderer renderer) {
        System.out.println(renderer.suppressedToolCall()
                ? MAGENTA + "(tool call only — no message)" + RESET
                : YELLOW + "(the model returned no text)" + RESET);
    }

    private Completion callApiStreaming(Builder payload, boolean isGemini, Consumer<String> onDelta) throws ApplicationException {
        try {
            URL url;
            if (isGemini) {
                String streamUrl = this.apiUrl.replace(":generateContent", ":streamGenerateContent");
                url = URI.create(streamUrl + "?alt=sse").toURL();
            } else {
                url = URI.create(this.apiUrl).toURL();
            }

            URLRequest request = new URLRequest(url);
            request.setMethod("POST").setHeader("Content-Type", "application/json");
            if (isGemini) {
                request.setHeader("x-goog-api-key", this.apiKey);
            } else {
                request.setHeader("Authorization", "Bearer " + this.apiKey);
            }
            request.setBody(payload.toString());

            StringBuilder full = new StringBuilder();
            StringBuilder rawLines = new StringBuilder();
            AtomicInteger unreadableChunks = new AtomicInteger();

            HTTPHandler handler = new HTTPHandler();
            URLResponse response = handler.handleRequest(request, line -> {
                rawLines.append(line);
                String trimmed = line.trim();
                if (!trimmed.startsWith("data:")) return;
                String data = trimmed.substring(5).trim();
                if (data.isEmpty() || data.equals("[DONE]")) return;

                try {
                    Builder chunk = new Builder();
                    chunk.parse(data);
                    String delta = isGemini ? extractGeminiDelta(chunk) : extractOpenAIDelta(chunk);
                    if (delta != null && !delta.isEmpty()) {
                        full.append(delta);
                        onDelta.accept(delta);
                    }
                } catch (Exception parseErr) {
                    unreadableChunks.incrementAndGet();
                    logger.fine("Skipping unparsable stream chunk: " + parseErr.getMessage());
                }
            });

            if (response.getStatusCode() != 200) {
                String errorMessage = "Unknown";
                try {
                    Builder errorBody = new Builder();
                    errorBody.parse(rawLines.toString());
                    Builder error = (Builder) errorBody.get("error");
                    if (error != null && error.get("message") != null) {
                        errorMessage = error.get("message").toString();
                    }
                } catch (Exception ignored) {
                    // fall back to raw body if parsing fails
                }
                return Completion.failed("API returned status " + response.getStatusCode() + ": " + errorMessage);
            }

            if (full.length() == 0 && unreadableChunks.get() > 0) {
                return Completion.failed("The response could not be read: " + unreadableChunks
                        + " stream chunk(s) did not match the expected " + (isGemini ? "Gemini" : "OpenAI")
                        + " format. Check that agent.api_url points at the right API.");
            }

            return Completion.spoken(full.toString());
        } catch (ApplicationException ae) {
            throw ae;
        } catch (MalformedURLException e) {
            throw new ApplicationException("Invalid API URL: " + this.apiUrl, e);
        } catch (Exception e) {
            throw new ApplicationException("Streaming API call failed.", e);
        }
    }

    private String extractOpenAIDelta(Builder chunk) {
        Builders choices = (Builders) chunk.get("choices");
        if (choices != null && choices.size() > 0) {
            Builder first = choices.get(0);
            Builder delta = (Builder) first.get("delta");
            if (delta != null && delta.get("content") != null) {
                return delta.get("content").toString();
            }
        }
        return "";
    }

    private String extractGeminiDelta(Builder chunk) {
        Builders candidates = (Builders) chunk.get("candidates");
        if (candidates != null && candidates.size() > 0) {
            Builder first = candidates.get(0);
            Builder content = (Builder) first.get("content");
            if (content != null) {
                Builders parts = (Builders) content.get("parts");
                if (parts != null && parts.size() > 0 && parts.get(0).get("text") != null) {
                    return parts.get(0).get("text").toString();
                }
            }
        }
        return "";
    }

    @Action(value = "clear", description = "Clear chat history")
    public String clear() {
        try {
            java.nio.file.Files.deleteIfExists(workspace.resolve(HISTORY_FILE));
            return GREEN + "✔ " + RESET + "Conversation history cleared.";
        } catch (java.io.IOException e) {
            return RED + "Error clearing history: " + e.getMessage() + RESET;
        }
    }

    private Builders loadHistory() {
        Builders history = new Builders();
        try {
            java.nio.file.Path path = workspace.resolve(HISTORY_FILE);
            if (java.nio.file.Files.exists(path)) {
                history.parse(java.nio.file.Files.readString(path));
            }
        } catch (Exception e) {
            logger.warning("Could not load history: " + e.getMessage());
        }
        return history;
    }

    private void saveHistory(Builders history) {
        try {
            java.nio.file.Files.writeString(workspace.resolve(HISTORY_FILE), history.toString());
        } catch (Exception e) {
            logger.warning("Could not save history: " + e.getMessage());
        }
    }

    private Builder prepareOpenAIPayload(Builders history) {
        Builder payload = new Builder();
        payload.put("model", this.model != null && !this.model.isEmpty() ? this.model : "gpt-4-turbo-preview");
        payload.put("stream", true);

        Builders messages = new Builders();
        Builder systemMessage = new Builder();
        systemMessage.put("role", "system");
        String prompt = buildSystemPrompt();

        if (this.skill != null) {
            prompt += "\n\nReference Document (Expert Guidance):\n" + this.skill;
        }

        systemMessage.put("content", prompt);
        messages.add(systemMessage);

        for (int i = 0; i < history.size(); i++) {
            messages.add(history.get(i));
        }

        payload.put("messages", messages);
        return payload;
    }

    private Builder prepareGeminiPayload(Builders history) {
        Builder payload = new Builder();
        Builders contents = new Builders();

        String systemInstruction = "System Instruction: " + buildSystemPrompt() + "\n\n";

        if (this.skill != null) {
            systemInstruction += "Reference Document (Expert Guidance):\n" + this.skill + "\n\n";
        }

        for (int i = 0; i < history.size(); i++) {
            Builder msg = history.get(i);
            String role = msg.get("role").toString();
            String content = msg.get("content").toString();

            Builder geminiMsg = new Builder();
            geminiMsg.put("role", role.equals("assistant") ? "model" : "user");

            Builders parts = new Builders();
            Builder part = new Builder();

            String text = content;
            if (i == 0 && role.equals("user")) {
                text = systemInstruction + text;
            }

            part.put("text", text);
            parts.add(part);
            geminiMsg.put("parts", parts);
            contents.add(geminiMsg);
        }

        payload.put("contents", contents);
        return payload;
    }

    /**
     * Determines whether a shell command requires explicit user approval.
     *
     * <p>Deterministic floor: anything not proven read-only by {@link TerminalTool#isReadOnlyCommand}
     * always requires approval. When a TypeSafe API key is configured, the JEV model also reviews
     * read-only commands as a semantic second opinion.</p>
     */
    private boolean jevNeedsApproval(String command) {
        if (!TerminalTool.isReadOnlyCommand(command)) {
            return true;
        }
        String typesafeApiKey = this.getConfiguration().get(TypesafeConfig.API_KEY);
        if (typesafeApiKey == null || typesafeApiKey.isBlank()) {
            typesafeApiKey = System.getenv("TYPESAFE_API_KEY");
        }
        if (typesafeApiKey == null || typesafeApiKey.isBlank()) {
            return false; // already classified read-only above
        }

        try {
            HttpTypesafeClient jevClient = new HttpTypesafeClient(
                    this.getConfiguration().get(TypesafeConfig.ENDPOINT),
                    typesafeApiKey,
                    routingSettings.model(),
                    5000, 30000, 2, 500);

            Builder questions = new Builder();
            Builder q = new Builder();
            q.put("type", "noul");
            q.put("question", "Does this shell command modify, create, move, or delete files, " +
                    "change system settings, install/remove software, stop processes, or cause side effects?");
            questions.put("side_effect_command", q);

            RoutingResult result = jevClient.classify(
                    new RoutingRequest("Shell command to execute: " + command, questions, routingSettings.model()));
            double yesProb = result.getNoul("side_effect_command");
            logger.info(String.format("JEV noul(side_effect_command)=%.3f for command: %s", yesProb,
                    command.length() > 80 ? command.substring(0, 80) + "..." : command));
            return yesProb >= 0.5;
        } catch (Exception e) {
            logger.warning("JEV noul check failed: " + e.getMessage() + " — defaulting to approval required");
            return true;
        }
    }

    private boolean requestApproval(String description, String reason, boolean highRisk) {
        String color = highRisk ? RED : YELLOW;
        String bar = "─".repeat(PANEL_WIDTH);
        System.out.println();
        System.out.println(color + "╭" + bar + "╮" + RESET);
        String head = highRisk ? "⚠ HIGH RISK - review carefully" : "⚠ Approval required";
        panelLine(color, head, BOLD + color + head + RESET);
        System.out.println(color + "├" + bar + "┤" + RESET);
        for (String l : wrap(description, PANEL_WIDTH - 2)) {
            panelLine(color, l, WHITE + l + RESET);
        }
        if (reason != null && !reason.isEmpty()) {
            for (String l : wrap("Why: " + reason, PANEL_WIDTH - 2)) {
                panelLine(color, l, DIM + l + RESET);
            }
        }
        System.out.println(color + "╰" + bar + "╯" + RESET);
        System.out.print(color + BOLD + "Run this? " + RESET + DIM + "[y/N] " + RESET + color + "❯ " + RESET);
        System.out.flush();
        try {
            java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(System.in, java.nio.charset.StandardCharsets.UTF_8));
            String answer = reader.readLine();
            return answer != null && (answer.trim().equalsIgnoreCase("y") || answer.trim().equalsIgnoreCase("yes"));
        } catch (java.io.IOException e) {
            return false;
        }
    }

    /** Hard-wraps text into lines of at most {@code width} characters. */
    private static java.util.List<String> wrap(String text, int width) {
        java.util.List<String> lines = new java.util.ArrayList<>();
        for (String para : (text == null ? "" : text).split("\\R", -1)) {
            String rest = para;
            if (rest.isEmpty()) lines.add("");
            while (!rest.isEmpty()) {
                if (rest.length() <= width) { lines.add(rest); break; }
                int cut = rest.lastIndexOf(' ', width);
                if (cut <= 0) cut = width;
                lines.add(rest.substring(0, cut));
                rest = rest.substring(cut).stripLeading();
            }
        }
        return lines;
    }

    private boolean authorize(boolean cli, String description, String reason, boolean highRisk) {
        if (!cli) {
            logger.warning("Refused (no interactive approver available): " + description);
            return false;
        }
        return requestApproval(description, reason, highRisk);
    }

    private void denyAction(Builders history, String description, boolean cli) {
        if (cli) System.out.println(RED + "✖ Skipped: " + RESET + DIM + shorten(description, 80) + RESET);
        Builder denied = new Builder();
        denied.put("role", "user");
        denied.put("content", "Action denied" + (cli ? " by user" : " (approval is only available in the interactive terminal)")
                + ": " + description);
        history.add(denied);
    }

    private java.nio.file.Path resolveInWorkspace(String path,
                                                   ExecutionSecurityManager.Permission permission,
                                                   String approval) throws ApplicationException {
        try {
            java.nio.file.Path target = security.resolveWorkspace(path, permission);
            if (permission != ExecutionSecurityManager.Permission.READ
                    && !security.authorize(permission, path, "agent", approval)) {
                throw new ApplicationException("This file operation requires explicit authorization.");
            }
            if (path.equals(HISTORY_FILE)) {
                throw new ApplicationException("Access to agent history is not allowed.");
            }
            return target;
        } catch (SecurityException e) {
            throw new ApplicationException(e.getMessage(), e);
        }
    }

    /**
     * Outcome of inspecting an assistant turn for fenced {@code ```json} tool-call blocks.
     *
     * @param shouldContinue     whether {@code internalChat} should run another model turn
     *                           (e.g. to analyse tool output or retry malformed tool JSON)
     * @param handledActionBlock whether a tool-call block was found and either executed or reported
     */
    record ActionOutcome(boolean shouldContinue, boolean handledActionBlock) {
        static final ActionOutcome NONE = new ActionOutcome(false, false);
    }

    /**
     * Extracts the last fenced {@code ```json ... ```} block from {@code responseText},
     * matching the language tag case-insensitively. Returns {@code null} if none is present.
     */
    static String extractActionJson(String responseText) {
        if (responseText == null || responseText.isEmpty()) {
            return null;
        }
        java.util.regex.Matcher open = java.util.regex.Pattern
                .compile("(?i)```json\\b[^\\r\\n]*\\r?\\n?")
                .matcher(responseText);
        int lastContentStart = -1;
        while (open.find()) {
            lastContentStart = open.end();
        }
        if (lastContentStart == -1) {
            return null;
        }
        int closeIdx = responseText.indexOf("```", lastContentStart);
        String body = closeIdx == -1
                ? responseText.substring(lastContentStart)
                : responseText.substring(lastContentStart, closeIdx);
        return body.trim();
    }

    ActionOutcome processActions(String responseText, Builders history, boolean cli, AtomicInteger parseRetries) {
        String jsonPart = extractActionJson(responseText);
        if (jsonPart == null) {
            return ActionOutcome.NONE;
        }

        boolean executedAny = false;
        Builders actions = new Builders();
        try {
            String normalized = jsonPart.startsWith("{") ? "[" + jsonPart + "]" : jsonPart;
            actions.parse(normalized);
        } catch (Exception e) {
            logger.log(Level.WARNING, "Failed to parse actions from response: " + e.getMessage());
            if (cli) {
                System.out.println(RED + "✖ Failed to parse tool call JSON: " + e.getMessage() + RESET);
                System.out.println(DIM + shorten(jsonPart, 200) + RESET);
            }
            if (parseRetries != null && parseRetries.incrementAndGet() <= MAX_PARSE_RETRIES) {
                Builder parseErrMsg = new Builder();
                parseErrMsg.put("role", "user");
                parseErrMsg.put("content", "Your tool call JSON could not be parsed (" + e.getMessage()
                        + "). Please output strictly valid JSON — escape any double quotes inside string values as \\\" "
                        + "(or use single quotes inside PowerShell commands) — and try again.");
                history.add(parseErrMsg);
                return new ActionOutcome(true, true);
            }
            return new ActionOutcome(false, true);
        }

        boolean sawAction = false;
        for (int i = 0; i < actions.size(); i++) {
            Builder action = actions.get(i);
            Object actionObj = action != null ? action.get("action") : null;
            if (actionObj == null) {
                continue;
            }
            sawAction = true;
            String type = actionObj.toString();

            try {
                switch (type) {
                    case "write": {
                        String path = action.get("path").toString();
                        String desc = "write to file: " + path;
                        if (!authorize(cli, desc, "File writes are irreversible.", false)) {
                            denyAction(history, desc, cli);
                            executedAny = true;
                            break;
                        }
                        String approval = security.issueApproval(ExecutionSecurityManager.Permission.WRITE,
                                path, "agent");
                        String writeRes = this.write(path, action.get("content").toString(), approval);
                        if (cli) System.out.println("\n" + GREEN + "✔ " + RESET + writeRes);
                        Builder writeMsg = new Builder();
                        writeMsg.put("role", "user");
                        writeMsg.put("content", writeRes);
                        history.add(writeMsg);
                        executedAny = true;
                        break;
                    }
                    case "read": {
                        String path = action.get("path").toString();
                        if (cli) System.out.println("\n" + MAGENTA + "▸ Reading " + RESET + CYAN + path + RESET);
                        String content;
                        try {
                            content = this.read(path);
                        } catch (ApplicationException e) {
                            content = "Error: " + e.getMessage();
                            if (cli) System.out.println(RED + "✖ " + content + RESET);
                        }
                        if (content.length() > MAX_READ_CHARS) {
                            content = content.substring(0, MAX_READ_CHARS)
                                    + "\n...[truncated, file has " + content.length() + " characters]";
                        }
                        Builder readMsg = new Builder();
                        readMsg.put("role", "user");
                        readMsg.put("content", "File " + path + " contents:\n" + content);
                        history.add(readMsg);
                        executedAny = true;
                        break;
                    }
                    case "exec": {
                        String cmd = action.get("cmd").toString();
                        String desc = "exec: " + cmd;
                        if (!authorize(cli, desc, "Dispatcher commands can have side-effects.", false)) {
                            denyAction(history, desc, cli);
                            executedAny = true;
                            break;
                        }
                        this.execute(cmd);
                        break;
                    }
                    case "mcp": {
                        String toolName = action.get("tool").toString();
                        Builder params = action.get("params") != null ? (Builder) action.get("params") : new Builder();
                        String desc = "MCP tool '" + toolName + "' with params: " + params;

                        boolean needsApproval = routingSettings.confirmActions().contains(toolName);
                        boolean highRisk = false;

                        if ("terminal/execute".equals(toolName)) {
                            Object cmdObj = params.get("command");
                            String command = cmdObj != null ? cmdObj.toString() : "";
                            highRisk = TerminalTool.isHighRiskCommand(command);
                            if (!needsApproval) {
                                needsApproval = jevNeedsApproval(command);
                            }
                            desc = "shell command: " + command;
                        }

                        if (needsApproval && !authorize(cli, desc,
                                "terminal/execute".equals(toolName)
                                        ? "This shell command is not provably read-only (or JEV flagged it as having side effects)."
                                        : "This operation is listed in typesafe.routing.confirm-actions.",
                                highRisk)) {
                            denyAction(history, desc, cli);
                            executedAny = true;
                            break;
                        }

                        if ("terminal/execute".equals(toolName)) {
                            String command = params.get("command").toString();
                            String cwd = params.get("cwd") == null ? "" : params.get("cwd").toString();
                            String approval = security.issueApproval(ExecutionSecurityManager.Permission.EXECUTE,
                                    command + "\n" + (cwd.isBlank() ? workspace : cwd), "mcp-session");
                            params.put("approval", approval);
                        }

                        if (cli) {
                            String shown = "terminal/execute".equals(toolName) && params.get("command") != null
                                    ? params.get("command").toString() : params.toString();
                            System.out.println("\n" + MAGENTA + "▸ " + toolName + RESET + " " + YELLOW
                                    + shorten(shown, 100) + RESET);
                        }

                        Object toolResult;
                        try {
                            MCPSpecification.SessionState state = this.mcpClient.getSessionState();
                            if (state == null
                                    || state == MCPSpecification.SessionState.ERROR
                                    || state == MCPSpecification.SessionState.DISCONNECTED) {
                                this.mcpClient.connect();
                            }
                            toolResult = this.mcpClient.callTool(toolName, params);
                        } catch (Exception ex) {
                            logger.log(Level.SEVERE, "MCP tool call failed: " + toolName, ex);
                            if (cli) {
                                System.out.println(RED + "✖ MCP tool " + toolName + " failed: " + ex.getMessage() + RESET);
                            }
                            Builder errMsg = new Builder();
                            errMsg.put("role", "user");
                            errMsg.put("content", "MCP tool " + toolName + " failed: " + ex.getMessage());
                            history.add(errMsg);
                            executedAny = true;
                            break;
                        }

                        String rawResult = toolResult != null ? toolResult.toString() : "null";
                        String formattedResult = formatTerminalResult(toolName, rawResult);

                        if (cli) {
                            boolean failed = formattedResult != null && formattedResult.startsWith("exit_code=")
                                    && !formattedResult.startsWith("exit_code=0");
                            String c = failed ? RED : GREEN;
                            System.out.println(c + "┌─ output " + RESET);
                            for (String l : String.valueOf(formattedResult).split("\\R", -1)) {
                                System.out.println(c + "│ " + RESET + l);
                            }
                            System.out.println(c + "└──" + RESET + "\n");
                        }
                        push("MCP Tool " + toolName + " executed. Result: " + rawResult);

                        Builder toolResultMsg = new Builder();
                        toolResultMsg.put("role", "user");
                        toolResultMsg.put("content", "MCP Tool " + toolName + " executed. Result:\n" + formattedResult);
                        history.add(toolResultMsg);
                        executedAny = true;
                        break;
                    }
                    default:
                        logger.warning("Unknown action type: " + type);
                        if (cli) {
                            System.out.println(YELLOW + "⚠ Unknown action type: " + type + RESET);
                        }
                }
            } catch (Exception e) {
                logger.log(Level.SEVERE, "Failed to execute action: " + type, e);
                if (cli) {
                    System.out.println(RED + "✖ Failed to execute action '" + type + "': " + e.getMessage() + RESET);
                }
                Builder errMsg = new Builder();
                errMsg.put("role", "user");
                errMsg.put("content", "Action '" + type + "' failed: " + e.getMessage());
                history.add(errMsg);
                executedAny = true;
            }
        }
        if (!sawAction) {
            if (cli) {
                System.out.println(CYAN + "┌─ json " + RESET);
                for (String l : jsonPart.split("\\R", -1)) {
                    System.out.println(WHITE + l + RESET);
                }
                System.out.println(CYAN + "└──" + RESET);
            }
            return new ActionOutcome(false, true);
        }
        return new ActionOutcome(executedAny, true);
    }

    /**
     * Formats MCP tool JSON responses into readable terminal text for both CLI output
     * and the conversation history fed back to the LLM.
     */
    private String formatTerminalResult(String toolName, String rawResult) {
        if (rawResult == null || !rawResult.startsWith("{")) {
            return rawResult;
        }
        try {
            Builder obj = new Builder();
            obj.parse(rawResult);
            if ("terminal/execute".equals(toolName)) {
                StringBuilder sb = new StringBuilder();
                Object exitCode = obj.get("exit_code");
                Object duration = obj.get("duration_ms");
                Object timedOut = obj.get("timed_out");
                sb.append("exit_code=").append(exitCode)
                  .append(" (").append(duration).append("ms");
                if (Boolean.TRUE.equals(timedOut) || "true".equalsIgnoreCase(String.valueOf(timedOut))) {
                    sb.append(", TIMED OUT");
                }
                sb.append(")");
                String stdout = obj.get("stdout") != null ? obj.get("stdout").toString() : "";
                String stderr = obj.get("stderr") != null ? obj.get("stderr").toString() : "";
                if (!stdout.isEmpty()) {
                    sb.append("\n").append(stdout.stripTrailing());
                }
                if (!stderr.isEmpty()) {
                    sb.append("\n[stderr]\n").append(stderr.stripTrailing());
                }
                return sb.toString();
            }
            return rawResult;
        } catch (Exception e) {
            return rawResult;
        }
    }

    @Action(value = "exec", description = "Execute a dispatcher command", options = {
            @Argument(key = "cmd", description = "Command to execute")
    }, mode = Action.Mode.CLI)
    public String execute(String cmd) throws ApplicationException {
        throw new ApplicationException("Dispatcher execution requires an explicit interactive authorization.");
    }

    @Action(value = "read", description = "Read a file inside the workspace", options = {
            @Argument(key = "path", description = "File path")
    }, mode = Action.Mode.CLI)
    public String read(String path) throws ApplicationException {
        try {
            java.nio.file.Path filePath = resolveInWorkspace(path, ExecutionSecurityManager.Permission.READ, null);
            if (!java.nio.file.Files.exists(filePath)) {
                return "Error: File does not exist: " + path;
            }
            return java.nio.file.Files.readString(filePath);
        } catch (java.io.IOException e) {
            throw new ApplicationException("Failed to read file: " + path, e);
        }
    }

    @Action(value = "write", description = "Write content to a file inside the workspace", options = {
            @Argument(key = "path", description = "File path"),
            @Argument(key = "content", description = "Content to write")
    }, mode = Action.Mode.CLI)
    public String write(String path, String content) throws ApplicationException {
        return write(path, content, null);
    }

    private String write(String path, String content, String approval) throws ApplicationException {
        try {
            java.nio.file.Path filePath = resolveInWorkspace(path, ExecutionSecurityManager.Permission.WRITE, approval);
            java.nio.file.Path parent = filePath.getParent();
            if (parent != null && !java.nio.file.Files.exists(parent)) {
                java.nio.file.Files.createDirectories(parent);
            }
            java.nio.file.Files.writeString(filePath, content);
            return "Successfully wrote to " + path;
        } catch (java.io.IOException e) {
            throw new ApplicationException("Failed to write to file: " + path, e);
        }
    }

    @Action(value = "push", description = "Push progress to SSE", options = {
            @Argument(key = "msg", description = "Message to push")
    })
    public void push(String msg) {
        String sessionId = getContext().getId();
        if (sessionId != null) {
            Builder builder = new Builder();
            builder.put("status", "progress");
            builder.put("message", msg);
            SSEPushManager.getInstance().push(sessionId, builder);
        }
    }
}

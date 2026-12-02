package org.tinystruct.app.tools;

import org.tinystruct.data.component.Builder;
import org.tinystruct.app.ExecutionSecurityManager;
import org.tinystruct.mcp.MCPException;
import org.tinystruct.mcp.MCPTool;
import org.tinystruct.system.Configuration;
import org.tinystruct.system.Settings;
import org.tinystruct.system.annotation.Action;
import org.tinystruct.system.annotation.Argument;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * MCP Terminal Tool — exposes shell command execution and working-directory
 * management as MCP-compatible tools.
 *
 * <p>Extends {@link MCPTool} so that every {@code @Action}-annotated method is
 * automatically registered as an individual MCP tool by
 * {@code MCPServer.registerTool()}.</p>
 *
 * <h2>Registered MCP Tools</h2>
 * <ul>
 *   <li>{@code terminal/info}    — OS, shell, user, hostname, and current working directory</li>
 *   <li>{@code terminal/cwd}     — current working directory</li>
 *   <li>{@code terminal/cd}      — change the session working directory</li>
 *   <li>{@code terminal/execute} — execute a shell command (PowerShell on Windows, sh/bash on Unix)</li>
 * </ul>
 */
public class TerminalTool extends MCPTool {

    private static final Logger logger = Logger.getLogger(TerminalTool.class.getName());

    /** Default command timeout in seconds. */
    private static final int DEFAULT_TIMEOUT_SECONDS = 30;

    /** Maximum allowed command timeout in seconds. */
    private static final int MAX_TIMEOUT_SECONDS = 300;

    /** Cap on captured stdout/stderr characters so huge output cannot flood the model context. */
    private static final int MAX_OUTPUT_CHARS = 20000;

    private volatile Path currentWorkingDirectory;
    private final ExecutionSecurityManager security;
    private final String configuredShell;
    private final int defaultTimeoutSeconds;

    // ─────────────────────────────────────────────────────────────────────────
    // Constructors
    // ─────────────────────────────────────────────────────────────────────────

    public TerminalTool() {
        this(Paths.get(".").toAbsolutePath().normalize(), loadConfiguredShell(), loadDefaultTimeout());
    }

    public TerminalTool(Path initialWorkingDirectory, String configuredShell, int defaultTimeoutSeconds) {
        super("terminal", "A set of tools for operating the computer via shell commands.");
        this.currentWorkingDirectory = initialWorkingDirectory.toAbsolutePath().normalize();
        this.security = new ExecutionSecurityManager(this.currentWorkingDirectory);
        this.configuredShell = configuredShell != null ? configuredShell.trim() : "";
        this.defaultTimeoutSeconds = clampTimeout(defaultTimeoutSeconds);
    }

    private static String loadConfiguredShell() {
        try {
            Configuration<String> settings = new Settings();
            String shell = settings.get("terminal.shell");
            return shell != null ? shell.trim() : "";
        } catch (Exception ignored) {
            return "";
        }
    }

    private static int loadDefaultTimeout() {
        try {
            Configuration<String> settings = new Settings();
            String raw = settings.get("terminal.timeout.seconds");
            if (raw != null && !raw.isBlank()) {
                return Integer.parseInt(raw.trim());
            }
        } catch (Exception ignored) {
            // fall through to default
        }
        return DEFAULT_TIMEOUT_SECONDS;
    }

    private static int clampTimeout(int seconds) {
        if (seconds <= 0) return DEFAULT_TIMEOUT_SECONDS;
        return Math.min(seconds, MAX_TIMEOUT_SECONDS);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // OS & shell detection
    // ─────────────────────────────────────────────────────────────────────────

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    public String resolveShellName() {
        if (!configuredShell.isEmpty()) {
            return configuredShell;
        }
        if (isWindows()) {
            return "powershell.exe";
        }
        return Files.isExecutable(Paths.get("/bin/bash")) ? "/bin/bash" : "/bin/sh";
    }

    private List<String> buildShellCommand(String command) {
        String shell = resolveShellName();
        String lower = shell.toLowerCase(Locale.ROOT);
        List<String> argv = new ArrayList<>();

        if (lower.endsWith("powershell.exe") || lower.endsWith("powershell")
                || lower.endsWith("pwsh.exe") || lower.endsWith("pwsh")) {
            argv.add(shell);
            argv.add("-NoProfile");
            argv.add("-NonInteractive");
            argv.add("-Command");
            // Ensure UTF-8 end to end on Windows consoles
            argv.add("$OutputEncoding = [System.Text.Encoding]::UTF8; " +
                    "[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; " + command);
        } else if (lower.endsWith("cmd.exe") || lower.equals("cmd")) {
            argv.add(shell);
            argv.add("/c");
            argv.add(command);
        } else {
            argv.add(shell);
            argv.add("-c");
            argv.add(command);
        }
        return argv;
    }

    // ─────────────────────────────────────────────────────────────────────────
    // terminal/info
    // ─────────────────────────────────────────────────────────────────────────

    @Action(
            value = "terminal/info",
            description = "Get operating system, architecture, hostname, user, default shell, and current working directory. " +
                    "READ-ONLY operation — does not modify the system."
    )
    public String info() throws MCPException {
        Builder result = new Builder();
        result.put("success", true);
        result.put("os_name", System.getProperty("os.name", "unknown"));
        result.put("os_version", System.getProperty("os.version", "unknown"));
        result.put("os_arch", System.getProperty("os.arch", "unknown"));
        result.put("is_windows", isWindows());
        result.put("shell", resolveShellName());
        result.put("user_name", System.getProperty("user.name", "unknown"));
        result.put("user_home", System.getProperty("user.home", ""));
        result.put("cwd", currentWorkingDirectory.toString());
        try {
            result.put("hostname", InetAddress.getLocalHost().getHostName());
        } catch (Exception e) {
            result.put("hostname", "unknown");
        }
        return result.toString();
    }

    // ─────────────────────────────────────────────────────────────────────────
    // terminal/cwd
    // ─────────────────────────────────────────────────────────────────────────

    @Action(
            value = "terminal/cwd",
            description = "Get the current working directory of the terminal session. " +
                    "READ-ONLY operation — does not modify the system."
    )
    public String cwd() throws MCPException {
        Builder result = new Builder();
        result.put("success", true);
        result.put("cwd", currentWorkingDirectory.toString());
        return result.toString();
    }

    // ─────────────────────────────────────────────────────────────────────────
    // terminal/cd
    // ─────────────────────────────────────────────────────────────────────────

    @Action(
            value = "terminal/cd",
            description = "Change the current working directory of the terminal session. " +
                    "Accepts an absolute path, relative path, or '~' for the user's home directory.",
            arguments = {
                    @Argument(key = "path", description = "Target directory path.", type = "string")
            }
    )
    public String cd(String path) throws MCPException {
        if (path == null || path.trim().isEmpty()) {
            throw new MCPException("Missing 'path' parameter.");
        }
        Path target = resolveDirectory(path.trim());
        if (!security.isWithinWorkspace(target)) {
            throw new MCPException("Changing directory outside the authorized workspace is not allowed.");
        }
        try {
            currentWorkingDirectory = target.toRealPath();
        } catch (IOException e) {
            currentWorkingDirectory = target.toAbsolutePath().normalize();
        }
        Builder result = new Builder();
        result.put("success", true);
        result.put("cwd", currentWorkingDirectory.toString());
        return result.toString();
    }

    private Path resolveDirectory(String rawPath) throws MCPException {
        String expanded = rawPath;
        if (expanded.equals("~")) {
            expanded = System.getProperty("user.home", ".");
        } else if (expanded.startsWith("~/") || expanded.startsWith("~\\")) {
            expanded = System.getProperty("user.home", ".") + expanded.substring(1);
        }

        Path p = Paths.get(expanded);
        Path target = p.isAbsolute()
                ? p.normalize()
                : currentWorkingDirectory.resolve(p).normalize();

        if (!Files.exists(target)) {
            throw new MCPException("Directory does not exist: " + target);
        }
        if (!Files.isDirectory(target)) {
            throw new MCPException("Path is not a directory: " + target);
        }
        return target;
    }

    // ─────────────────────────────────────────────────────────────────────────
    // terminal/execute
    // ─────────────────────────────────────────────────────────────────────────

    public String execute(String command) throws MCPException {
        return execute(command, null, null, null);
    }

    public String execute(String command, String cwd, Integer timeout) throws MCPException {
        return execute(command, cwd, timeout, null);
    }

    /**
     * The approval token is intentionally an exact-operation capability. It is
     * never accepted for a different command, directory, caller, or permission.
     */
    @Action(
            value = "terminal/execute",
            description = "Execute a command after exact-operation authorization.",
            arguments = {
                    @Argument(key = "command", description = "The shell command to execute.", type = "string"),
                    @Argument(key = "cwd", description = "Optional workspace directory.", type = "string", optional = true),
                    @Argument(key = "timeout", description = "Optional timeout in seconds.", type = "integer", optional = true),
                    @Argument(key = "approval", description = "Single-use exact-operation approval capability.", type = "string", optional = true)
            }
    )
    public String execute(String command, String cwd, Integer timeout, String approval) throws MCPException {
        if (command == null || command.trim().isEmpty()) {
            throw new MCPException("Missing 'command' parameter.");
        }

        Path workDir = (cwd != null && !cwd.trim().isEmpty())
                ? resolveDirectory(cwd.trim())
                : currentWorkingDirectory;
        if (!security.isWithinWorkspace(workDir)) {
            throw new MCPException("Execution outside the authorized workspace is not allowed.");
        }
        boolean readOnly = isReadOnlyCommand(command) && !ExecutionSecurityManager.isSensitiveText(command);
        ExecutionSecurityManager.Permission permission = readOnly
                ? ExecutionSecurityManager.Permission.READ : ExecutionSecurityManager.Permission.EXECUTE;
        if (!security.authorize(permission, command + "\n" + workDir,
                "mcp-session", approval)) {
            throw new MCPException(readOnly
                    ? "Execution denied by security policy."
                    : "Execution requires explicit authorization for this exact command and directory.");
        }
        int effectiveTimeout = (timeout != null && timeout > 0)
                ? clampTimeout(timeout)
                : defaultTimeoutSeconds;

        List<String> argv = buildShellCommand(command);
        long startNanos = System.nanoTime();

        ProcessBuilder pb = new ProcessBuilder(argv);
        pb.directory(workDir.toFile());
        pb.redirectErrorStream(false);

        Process process;
        try {
            process = pb.start();
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Failed to start shell process: " + resolveShellName(), e);
            throw new MCPException("Failed to start the configured shell.", e);
        }

        // Drain stdout and stderr concurrently so large output cannot deadlock the child process.
        StreamCollector stdoutCollector = new StreamCollector(process.getInputStream());
        StreamCollector stderrCollector = new StreamCollector(process.getErrorStream());
        Thread stdoutThread = new Thread(stdoutCollector, "terminal-stdout");
        Thread stderrThread = new Thread(stderrCollector, "terminal-stderr");
        stdoutThread.setDaemon(true);
        stderrThread.setDaemon(true);
        stdoutThread.start();
        stderrThread.start();

        boolean finished;
        try {
            finished = process.waitFor(effectiveTimeout, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new MCPException("Command execution interrupted.");
        }

        boolean timedOut = !finished;
        if (timedOut) {
            process.destroyForcibly();
        }

        try {
            stdoutThread.join(2000);
            stderrThread.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        int exitCode = timedOut ? -1 : process.exitValue();
        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

        String stdout = truncateOutput(stdoutCollector.getOutput());
        String stderr = truncateOutput(stderrCollector.getOutput());

        Builder result = new Builder();
        result.put("success", !timedOut && exitCode == 0);
        result.put("command", command);
        result.put("cwd", workDir.toString());
        result.put("shell", resolveShellName());
        result.put("exit_code", exitCode);
        result.put("timed_out", timedOut);
        result.put("duration_ms", durationMs);
        result.put("stdout", stdout);
        result.put("stderr", stderr);
        return result.toString();
    }

    private static String truncateOutput(String output) {
        if (output == null) return "";
        if (output.length() <= MAX_OUTPUT_CHARS) return output;
        return output.substring(0, MAX_OUTPUT_CHARS)
                + "\n...[truncated, total " + output.length() + " characters]";
    }

    private static final class StreamCollector implements Runnable {
        private final InputStream in;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        StreamCollector(InputStream in) {
            this.in = in;
        }

        @Override
        public void run() {
            byte[] chunk = new byte[4096];
            int n;
            int maxBytes = (MAX_OUTPUT_CHARS + 1024) * 4;
            try (InputStream stream = in) {
                while ((n = stream.read(chunk)) != -1) {
                    if (buffer.size() < maxBytes) {
                        buffer.write(chunk, 0, Math.min(n, maxBytes - buffer.size()));
                    }
                }
            } catch (IOException ignored) {
                // Stream closed when process terminated
            }
        }

        String getOutput() {
            return buffer.toString(StandardCharsets.UTF_8);
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // MCPTool override
    // ─────────────────────────────────────────────────────────────────────────

    @Override
    protected Object executeLocally(Builder builder) throws MCPException {
        throw new MCPException("Use individual @Action-annotated methods via MCPServer.registerTool().");
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Safety classifiers (deterministic floor)
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Commands that are unconditionally read-only (inspection, listing, filtering, formatting).
     * Lowercase without ".exe".
     */
    private static final Set<String> ALWAYS_READ_ONLY_COMMANDS = Set.of(
            // Unix & cross-platform
            "ls", "ll", "dir", "pwd", "whoami", "hostname", "uname", "date", "uptime", "id",
            "df", "du", "free", "ps", "echo", "printf", "cat", "head", "tail",
            "wc", "grep", "egrep", "fgrep", "rg", "which", "where", "whereis", "type", "file",
            "stat", "tree", "lsblk", "lscpu", "lsmem", "lsusb", "lspci", "ifconfig", "netstat",
            "ss", "ping", "nslookup", "dig", "traceroute", "tracert", "arp", "cal", "arch",
            "nproc", "lsof", "cut", "tr", "uniq", "diff", "cmp", "md5sum", "sha256sum", "shasum",
            "cksum", "basename", "dirname", "realpath", "readlink", "man", "help",
            // Windows & PowerShell cmdlets/aliases
            "get-childitem", "gci", "get-content", "gc", "get-location", "gl", "get-process",
            "gps", "get-service", "gsv", "get-item", "gi", "get-itemproperty", "gp", "get-date",
            "get-host", "get-computerinfo", "get-ciminstance", "get-wmiobject", "get-volume",
            "get-psdrive", "get-netipaddress", "get-nettcpconnection", "get-netadapter",
            "get-netroute", "get-dnsclientserveraddress", "get-disk", "get-partition",
            "get-hotfix", "get-timezone", "get-culture", "get-uiculture", "get-executionpolicy",
            "select-object", "select", "where-object", "sort-object", "measure-object", "measure",
            "format-table", "ft", "format-list", "fl", "format-wide", "fw", "select-string", "sls",
            "test-path", "test-connection", "test-netconnection", "resolve-path", "split-path",
            "join-path", "out-string", "convertto-json", "convertto-csv", "systeminfo", "tasklist",
            "ipconfig", "ver", "vol", "findstr", "chcp", "driverquery", "fc"
    );

    private static final Set<String> VERSION_CHECK_COMMANDS = Set.of(
            "java", "javac", "node", "npm", "npx", "pnpm", "yarn", "python", "python3", "py",
            "mvn", "mvnw", "gradle", "go", "rustc", "cargo", "dotnet", "php", "ruby", "perl",
            "gcc", "g++", "clang", "cmake", "make", "git", "docker", "kubectl", "pwsh", "powershell"
    );

    private static final Set<String> READ_ONLY_GIT_SUBCOMMANDS = Set.of(
            "status", "log", "diff", "show", "rev-parse", "describe", "ls-files",
            "blame", "shortlog", "reflog", "ls-tree", "cat-file", "version"
    );

    private static final Set<String> READ_ONLY_DOCKER_SUBCOMMANDS = Set.of(
            "ps", "images", "info", "version", "logs", "inspect", "top", "port", "diff", "history"
    );

    private static final Set<String> READ_ONLY_KUBECTL_SUBCOMMANDS = Set.of(
            "get", "describe", "logs", "version", "cluster-info", "api-resources",
            "api-versions", "explain", "top"
    );

    private static final Set<String> READ_ONLY_PKG_SUBCOMMANDS = Set.of(
            "list", "ls", "show", "info", "search", "view", "outdated", "freeze", "check", "why"
    );

    private static final Set<String> FIND_FORBIDDEN_FLAGS = Set.of(
            "-exec", "-execdir", "-ok", "-okdir", "-delete", "-fprint", "-fprintf", "-fls"
    );

    /**
     * Patterns that indicate a particularly destructive or high-impact command.
     * Used to display a prominent {@code [HIGH RISK]} warning in the approval prompt.
     */
    private static final Pattern HIGH_RISK_PATTERN = Pattern.compile(
            "(?i)" +
            "(\\brm\\s+-[a-z]*[rf][a-z]*\\b" +
            "|\\bremove-item\\b.*(-recurse|-force)" +
            "|\\b(del|erase)\\s+/[a-z]*[sfq]" +
            "|\\b(rmdir|rd)\\s+/[a-z]*s" +
            "|\\b(format|format-volume|clear-disk|mkfs|fdisk|parted|diskpart|bcdedit)\\b" +
            "|\\bdd\\s+if=" +
            "|\\b(shutdown|reboot|poweroff|halt|restart-computer|stop-computer)\\b" +
            "|\\binit\\s+[06]\\b" +
            "|\\b(kill\\s+-9|killall|taskkill\\s+/f|stop-process\\b.*-force)" +
            "|\\b(chmod\\s+-R|chown\\s+-R|chmod\\s+777)\\b" +
            "|\\breg\\s+delete\\b" +
            "|\\b(sudo|runas)\\b" +
            "|\\b(invoke-expression|iex)\\b" +
            "|\\|\\s*(sh|bash|zsh|pwsh|powershell|iex)\\b)"
    );

    /**
     * Returns {@code true} if the command matches known high-impact / destructive patterns.
     */
    public static boolean isHighRiskCommand(String command) {
        if (command == null || command.isBlank()) return false;
        return HIGH_RISK_PATTERN.matcher(command).find();
    }

    /**
     * Conservative classifier: {@code true} only when the command is demonstrably read-only.
     *
     * <p>Rejects command chaining ({@code ;}, {@code &&}, {@code ||}, {@code &}),
     * subshells ({@code $(...)}, backticks), I/O redirection ({@code >}, {@code <}),
     * and multi-line scripts. Single pipelines ({@code |}) are allowed only when every
     * stage in the pipeline is itself read-only.</p>
     *
     * <p>A false negative only costs an extra approval prompt; a false positive would skip one.</p>
     */
    public static boolean isReadOnlyCommand(String command) {
        if (command == null) return false;
        String trimmed = command.trim();
        if (trimmed.isEmpty()) return false;

        // Multi-line scripts, command substitution, and backticks are never auto-approved.
        if (trimmed.contains("\n") || trimmed.contains("\r")
                || trimmed.contains("$(") || trimmed.contains("`")) {
            return false;
        }

        // Split into pipeline stages on unquoted '|', rejecting forbidden operators outside quotes.
        List<String> stages = splitPipelineIfSafe(trimmed);
        if (stages == null || stages.isEmpty()) {
            return false;
        }

        for (String stage : stages) {
            if (!isSingleReadOnlyStage(stage)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Splits a command into pipeline stages on unquoted {@code |}, returning {@code null}
     * if any unbalanced quote or forbidden shell operator ({@code ;}, {@code &&}, {@code ||},
     * {@code &}, {@code >}, {@code <}) is encountered outside quotes.
     */
    private static List<String> splitPipelineIfSafe(String command) {
        List<String> stages = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        char quote = 0;

        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);

            if (quote != 0) {
                current.append(c);
                if (c == '\\' && quote == '"' && i + 1 < command.length()) {
                    current.append(command.charAt(++i));
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }

            if (c == '\'' || c == '"') {
                quote = c;
                current.append(c);
                continue;
            }

            // Forbidden unquoted operators: chaining, backgrounding, redirection, script blocks
            if (c == ';' || c == '&' || c == '>' || c == '<' || c == '{' || c == '}') {
                return null;
            }

            if (c == '|') {
                // Reject '||' (logical OR) or '|&'
                if (i + 1 < command.length() && (command.charAt(i + 1) == '|' || command.charAt(i + 1) == '&')) {
                    return null;
                }
                String stage = current.toString().trim();
                if (stage.isEmpty()) return null;
                stages.add(stage);
                current.setLength(0);
                continue;
            }

            current.append(c);
        }

        // Unbalanced quotes
        if (quote != 0) return null;

        String tail = current.toString().trim();
        if (tail.isEmpty()) return null;
        stages.add(tail);
        return stages;
    }

    /**
     * Tokenizes a single pipeline stage on whitespace, respecting single and double quotes.
     */
    private static List<String> tokenizeStage(String stage) {
        List<String> tokens = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;

        for (int i = 0; i < stage.length(); i++) {
            char c = stage.charAt(i);
            if (quote != 0) {
                if (c == '\\' && quote == '"' && i + 1 < stage.length()) {
                    cur.append(stage.charAt(++i));
                } else if (c == quote) {
                    quote = 0;
                } else {
                    cur.append(c);
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (Character.isWhitespace(c)) {
                if (cur.length() > 0) {
                    tokens.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) {
            tokens.add(cur.toString());
        }
        return tokens;
    }

    private static boolean isSingleReadOnlyStage(String stage) {
        List<String> tokens = tokenizeStage(stage);
        if (tokens.isEmpty()) return false;

        String rawCmd = tokens.get(0);
        // Variable assignments or PowerShell call operators are not auto-approved
        if (rawCmd.contains("=") || rawCmd.startsWith("$") || rawCmd.equals(".")) {
            return false;
        }

        String cmd = normalizeCommandName(rawCmd);

        if (ALWAYS_READ_ONLY_COMMANDS.contains(cmd)) {
            return true;
        }

        // Version checks like `java -version`, `node -v`, `python --version`
        if (VERSION_CHECK_COMMANDS.contains(cmd) && tokens.size() == 2) {
            String flag = tokens.get(1).toLowerCase(Locale.ROOT);
            if (flag.equals("-v") || flag.equals("--version") || flag.equals("-version")) {
                return true;
            }
        }

        switch (cmd) {
            case "env":
                // Environment output can disclose provider keys and cloud credentials.
                return false;

            case "sort":
                for (int i = 1; i < tokens.size(); i++) {
                    String t = tokens.get(i).toLowerCase(Locale.ROOT);
                    if (t.equals("-o") || t.startsWith("-o") || t.equals("--output") || t.startsWith("--output=")) {
                        return false;
                    }
                }
                return true;

            case "find":
                for (int i = 1; i < tokens.size(); i++) {
                    if (FIND_FORBIDDEN_FLAGS.contains(tokens.get(i).toLowerCase(Locale.ROOT))) {
                        return false;
                    }
                }
                return true;

            case "git":
                return isReadOnlyGit(tokens);

            case "docker":
                return tokens.size() >= 2 && READ_ONLY_DOCKER_SUBCOMMANDS.contains(tokens.get(1).toLowerCase(Locale.ROOT));

            case "kubectl":
                return tokens.size() >= 2 && READ_ONLY_KUBECTL_SUBCOMMANDS.contains(tokens.get(1).toLowerCase(Locale.ROOT));

            case "ip":
                return isReadOnlyIp(tokens);

            case "sc":
                if (tokens.size() < 2) return false;
                String scSub = tokens.get(1).toLowerCase(Locale.ROOT);
                return scSub.equals("query") || scSub.equals("queryex") || scSub.equals("qc");

            case "npm":
            case "pnpm":
            case "yarn":
            case "pip":
            case "pip3":
            case "winget":
            case "choco":
            case "brew":
            case "apt":
            case "dpkg":
            case "rpm":
                return tokens.size() >= 2 && READ_ONLY_PKG_SUBCOMMANDS.contains(tokens.get(1).toLowerCase(Locale.ROOT));

            default:
                return false;
        }
    }

    private static boolean isReadOnlyGit(List<String> tokens) {
        if (tokens.size() < 2) return false;
        // Skip global -C <dir> flag if present
        int idx = 1;
        while (idx < tokens.size() && tokens.get(idx).equals("-C") && idx + 1 < tokens.size()) {
            idx += 2;
        }
        if (idx >= tokens.size()) return false;
        String sub = tokens.get(idx).toLowerCase(Locale.ROOT);
        if (READ_ONLY_GIT_SUBCOMMANDS.contains(sub)) {
            return true;
        }
        if (sub.equals("branch")) {
            // Only listing branches: no delete/move/copy flags, no bare new-branch argument
            for (int i = idx + 1; i < tokens.size(); i++) {
                String t = tokens.get(i);
                if (t.equals("-d") || t.equals("-D") || t.equals("-m") || t.equals("-M")
                        || t.equals("-c") || t.equals("-C") || t.startsWith("--delete")
                        || t.startsWith("--move") || t.startsWith("--copy") || !t.startsWith("-")) {
                    return false;
                }
            }
            return true;
        }
        if (sub.equals("tag")) {
            for (int i = idx + 1; i < tokens.size(); i++) {
                String t = tokens.get(i);
                if (!t.equals("-l") && !t.equals("--list")) {
                    return false;
                }
            }
            return true;
        }
        if (sub.equals("remote")) {
            if (idx + 1 == tokens.size()) return true;
            String arg = tokens.get(idx + 1);
            return arg.equals("-v") || arg.equals("--verbose") || arg.equals("show");
        }
        return false;
    }

    private static boolean isReadOnlyIp(List<String> tokens) {
        if (tokens.size() < 2) return false;
        String sub = tokens.get(1).toLowerCase(Locale.ROOT);
        if (!Set.of("addr", "address", "a", "route", "r", "link", "l", "neigh", "n").contains(sub)) {
            return false;
        }
        for (int i = 2; i < tokens.size(); i++) {
            String t = tokens.get(i).toLowerCase(Locale.ROOT);
            if (Set.of("add", "del", "delete", "set", "change", "replace", "flush", "append").contains(t)) {
                return false;
            }
        }
        return true;
    }

    private static String normalizeCommandName(String raw) {
        // Strip leading path if invoked as /usr/bin/ls or C:\Windows\System32\ipconfig.exe
        int slash = Math.max(raw.lastIndexOf('/'), raw.lastIndexOf('\\'));
        String base = slash >= 0 ? raw.substring(slash + 1) : raw;
        String lower = base.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".exe")) {
            lower = lower.substring(0, lower.length() - 4);
        }
        return lower;
    }
}

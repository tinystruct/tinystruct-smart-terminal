package org.tinystruct.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/** Application security boundary for terminal, file, and MCP operations. */
public final class ExecutionSecurityManager {
    public enum Permission { READ, WRITE, EXECUTE }

    private static final Logger logger = Logger.getLogger(ExecutionSecurityManager.class.getName());
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ExecutionSecurityManager SHARED = new ExecutionSecurityManager(
            Paths.get(".").toAbsolutePath().normalize());
    private static final Set<String> SENSITIVE_NAMES = Set.of(
            ".env", ".git-credentials", "credentials", "credentials.json",
            "secrets.yml", "secrets.yaml", "application.properties", "config.json");
    private static final ConcurrentHashMap<String, Approval> APPROVALS = new ConcurrentHashMap<>();

    private final Path workspace;

    public ExecutionSecurityManager(Path workspace) {
        Path resolved;
        try {
            resolved = workspace.toAbsolutePath().normalize().toRealPath();
        } catch (Exception e) {
            resolved = workspace.toAbsolutePath().normalize();
        }
        this.workspace = resolved;
    }

    public static ExecutionSecurityManager shared() { return SHARED; }

    public Path workspace() { return workspace; }

    public Path resolveWorkspace(String rawPath, Permission permission) throws SecurityException {
        if (rawPath == null || rawPath.isBlank()) throw new SecurityException("Path is required.");
        try {
            Path candidate = workspace.resolve(rawPath).normalize();
            Path existing = candidate;
            while (existing != null && !Files.exists(existing)) existing = existing.getParent();
            if (existing == null || !existing.toRealPath().startsWith(workspace)) {
                throw new SecurityException("Path is outside the authorized workspace.");
            }
            if (isSensitive(candidate)) {
                audit(permission, candidate.toString(), false, "sensitive resource");
                throw new SecurityException("Access to sensitive resource is denied.");
            }
            audit(permission, candidate.toString(), true, "workspace policy");
            return candidate;
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            throw new SecurityException("Unable to resolve workspace path.", e);
        }
    }

    public boolean isWithinWorkspace(Path path) {
        try {
            return path.toAbsolutePath().normalize().toRealPath().startsWith(workspace);
        } catch (Exception e) {
            return path.toAbsolutePath().normalize().startsWith(workspace);
        }
    }

    public boolean isSensitive(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        for (Path part : absolute) {
            if (part.getFileName() == null) continue;
            String name = part.getFileName().toString().toLowerCase(Locale.ROOT);
            if (name.equals(".ssh") || name.equals(".aws") || name.equals(".gnupg")
                    || name.equals(".kube") || name.equals(".git")) return true;
            if (name.equals(".env") || name.startsWith(".env.") || SENSITIVE_NAMES.contains(name)) return true;
            if ((name.startsWith("id_") && !name.endsWith(".pub")) || name.equals("known_hosts")) return true;
        }
        return false;
    }

    /** Creates a single-use approval bound to the exact permission and operation. */
    public String issueApproval(Permission permission, String operation, String caller) {
        String token = randomToken();
        APPROVALS.put(token, new Approval(fingerprint(permission, operation, caller), System.nanoTime()));
        audit(permission, operation, true, "approval issued");
        return token;
    }

    public boolean authorize(Permission permission, String operation, String caller, String approvalToken) {
        boolean safeRead = permission == Permission.READ && !isSensitiveText(operation);
        if (safeRead) {
            audit(permission, operation, true, "default read policy");
            return true;
        }
        if (approvalToken == null || approvalToken.isBlank()) {
            audit(permission, operation, false, "approval required");
            return false;
        }
        Approval approval = APPROVALS.remove(approvalToken);
        boolean allowed = approval != null && approval.fingerprint.equals(fingerprint(permission, operation, caller));
        audit(permission, operation, allowed, allowed ? "approved" : "invalid approval");
        return allowed;
    }

    public static boolean isSensitiveText(String value) {
        if (value == null) return false;
        String lower = value.toLowerCase(Locale.ROOT);
        return lower.matches(".*(^|[\\s'\"/\\\\])(.env([.\\s'\"/\\\\]|$)|id_rsa|id_ed25519|.ssh|.aws|.git-credentials|credentials(.json)?|application\\.properties|config\\.json)([\\s'\"/\\\\]|$).*" );
    }

    private static String fingerprint(Permission permission, String operation, String caller) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                    (permission + "\n" + operation + "\n" + caller).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static void audit(Permission permission, String operation, boolean allowed, String reason) {
        logger.info(() -> "security operation=" + permission + " resource=" + safe(operation)
                + " decision=" + (allowed ? "allow" : "deny") + " reason=" + reason);
    }

    private static String safe(String operation) {
        if (operation == null) return "null";
        // Commands and paths may contain secrets; audit only a stable identifier.
        return "sha256:" + fingerprint(Permission.READ, operation, "audit").substring(0, 16);
    }

    private record Approval(String fingerprint, long createdNanos) { }
}

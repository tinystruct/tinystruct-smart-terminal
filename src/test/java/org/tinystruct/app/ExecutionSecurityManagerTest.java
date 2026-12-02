package org.tinystruct.app;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ExecutionSecurityManagerTest {
    @Test
    void approvalsAreBoundToTheExactOperationAndCannotBeReused(@TempDir Path workspace) {
        ExecutionSecurityManager security = new ExecutionSecurityManager(workspace);
        String token = security.issueApproval(ExecutionSecurityManager.Permission.WRITE, "a.txt", "agent");

        assertFalse(security.authorize(ExecutionSecurityManager.Permission.WRITE, "b.txt", "agent", token));
        assertFalse(security.authorize(ExecutionSecurityManager.Permission.WRITE, "a.txt", "agent", token));
    }

    @Test
    void sensitiveFilesAndTraversalAreDenied(@TempDir Path workspace) throws Exception {
        ExecutionSecurityManager security = new ExecutionSecurityManager(workspace);
        Files.writeString(workspace.resolve(".env"), "SECRET=never-return");

        assertThrows(SecurityException.class,
                () -> security.resolveWorkspace(".env", ExecutionSecurityManager.Permission.READ));
        assertThrows(SecurityException.class,
                () -> security.resolveWorkspace(".." + Path.of("outside.txt"), ExecutionSecurityManager.Permission.READ));
    }

    @Test
    void harmlessReadIsAllowedButExecutionRequiresApproval() {
        ExecutionSecurityManager security = new ExecutionSecurityManager(Path.of("."));
        assertTrue(security.authorize(ExecutionSecurityManager.Permission.READ, "pwd", "mcp", null));
        assertFalse(security.authorize(ExecutionSecurityManager.Permission.EXECUTE, "rm -rf x", "mcp", null));
    }
}

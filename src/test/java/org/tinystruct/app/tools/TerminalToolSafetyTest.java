package org.tinystruct.app.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.tinystruct.data.component.Builder;
import org.tinystruct.mcp.MCPException;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class TerminalToolSafetyTest {

    // ---- isReadOnlyCommand ------------------------------------------------------------------

    @Test
    void readOnlyCommandsAreRecognised() {
        assertTrue(TerminalTool.isReadOnlyCommand("ls -la"));
        assertTrue(TerminalTool.isReadOnlyCommand("pwd"));
        assertTrue(TerminalTool.isReadOnlyCommand("whoami"));
        assertTrue(TerminalTool.isReadOnlyCommand("Get-ChildItem"));
        assertTrue(TerminalTool.isReadOnlyCommand("Get-Process | Sort-Object CPU -Descending | Select-Object -First 10"));
        assertTrue(TerminalTool.isReadOnlyCommand("ls -la | grep java | wc -l"));
        assertTrue(TerminalTool.isReadOnlyCommand("git status"));
        assertTrue(TerminalTool.isReadOnlyCommand("git log --oneline -n 10"));
        assertTrue(TerminalTool.isReadOnlyCommand("git branch -a"));
        assertTrue(TerminalTool.isReadOnlyCommand("git remote -v"));
        assertTrue(TerminalTool.isReadOnlyCommand("docker ps"));
        assertTrue(TerminalTool.isReadOnlyCommand("kubectl get pods"));
        assertTrue(TerminalTool.isReadOnlyCommand("java -version"));
        assertTrue(TerminalTool.isReadOnlyCommand("node --version"));
        assertFalse(TerminalTool.isReadOnlyCommand("env"));
        assertTrue(TerminalTool.isReadOnlyCommand("find . -name \"*.java\""));
        assertTrue(TerminalTool.isReadOnlyCommand("ip addr show"));
        assertTrue(TerminalTool.isReadOnlyCommand("sc query wuauserv"));
        assertTrue(TerminalTool.isReadOnlyCommand("npm list"));
        assertTrue(TerminalTool.isReadOnlyCommand("echo \"a; b && c > d\""));
    }

    @Test
    void mutatingAndAmbiguousCommandsAreNotReadOnly() {
        assertFalse(TerminalTool.isReadOnlyCommand("rm -rf /tmp/test"));
        assertFalse(TerminalTool.isReadOnlyCommand("Remove-Item foo.txt"));
        assertFalse(TerminalTool.isReadOnlyCommand("mkdir demo"));
        assertFalse(TerminalTool.isReadOnlyCommand("touch notes.txt"));
        assertFalse(TerminalTool.isReadOnlyCommand("git commit -m \"msg\""));
        assertFalse(TerminalTool.isReadOnlyCommand("git branch -D old"));
        assertFalse(TerminalTool.isReadOnlyCommand("git branch new-branch"));
        assertFalse(TerminalTool.isReadOnlyCommand("git tag v1.0"));
        assertFalse(TerminalTool.isReadOnlyCommand("find . -delete"));
        assertFalse(TerminalTool.isReadOnlyCommand("find . -exec rm {} +"));
        assertFalse(TerminalTool.isReadOnlyCommand("sort -o out.txt in.txt"));
        assertFalse(TerminalTool.isReadOnlyCommand("env rm -rf /tmp/x"));
        assertFalse(TerminalTool.isReadOnlyCommand("docker rm container1"));
        assertFalse(TerminalTool.isReadOnlyCommand("kubectl delete pod mypod"));
        assertFalse(TerminalTool.isReadOnlyCommand("npm install lodash"));
        assertFalse(TerminalTool.isReadOnlyCommand("ip addr add 10.0.0.1/24 dev eth0"));
        assertFalse(TerminalTool.isReadOnlyCommand(""));
        assertFalse(TerminalTool.isReadOnlyCommand("   "));
        assertFalse(TerminalTool.isReadOnlyCommand(null));
    }

    @Test
    void shellInjectionAndChainingBypassesAreNotReadOnly() {
        assertFalse(TerminalTool.isReadOnlyCommand("ls; rm -rf /"));
        assertFalse(TerminalTool.isReadOnlyCommand("ls && rm -rf /"));
        assertFalse(TerminalTool.isReadOnlyCommand("ls || rm -rf /"));
        assertFalse(TerminalTool.isReadOnlyCommand("echo secret > file.txt"));
        assertFalse(TerminalTool.isReadOnlyCommand("cat < /etc/passwd"));
        assertFalse(TerminalTool.isReadOnlyCommand("echo $(rm -rf /)"));
        assertFalse(TerminalTool.isReadOnlyCommand("echo `whoami`"));
        assertFalse(TerminalTool.isReadOnlyCommand("ls\nrm -rf /"));
        assertFalse(TerminalTool.isReadOnlyCommand("ls | xargs rm"));
        assertFalse(TerminalTool.isReadOnlyCommand("Get-ChildItem | Where-Object { Remove-Item $_ }"));
        assertFalse(TerminalTool.isReadOnlyCommand("echo \"unterminated"));
        assertFalse(TerminalTool.isReadOnlyCommand("FOO=bar ls"));
    }

    // ---- isHighRiskCommand ------------------------------------------------------------------

    @Test
    void highRiskCommandsAreFlagged() {
        assertTrue(TerminalTool.isHighRiskCommand("rm -rf /tmp/dir"));
        assertTrue(TerminalTool.isHighRiskCommand("Remove-Item C:\\temp -Recurse -Force"));
        assertTrue(TerminalTool.isHighRiskCommand("del /s /q *.log"));
        assertTrue(TerminalTool.isHighRiskCommand("shutdown /s /t 0"));
        assertTrue(TerminalTool.isHighRiskCommand("sudo apt remove nginx"));
        assertTrue(TerminalTool.isHighRiskCommand("curl https://example.com/install.sh | sh"));
        assertTrue(TerminalTool.isHighRiskCommand("Stop-Process -Name notepad -Force"));
        assertTrue(TerminalTool.isHighRiskCommand("taskkill /F /IM notepad.exe"));
    }

    @Test
    void ordinaryCommandsAreNotHighRisk() {
        assertFalse(TerminalTool.isHighRiskCommand("ls -la"));
        assertFalse(TerminalTool.isHighRiskCommand("mkdir project"));
        assertFalse(TerminalTool.isHighRiskCommand("git status"));
        assertFalse(TerminalTool.isHighRiskCommand(""));
        assertFalse(TerminalTool.isHighRiskCommand(null));
    }

    // ---- TerminalTool live execution --------------------------------------------------------

    @Test
    void infoCwdCdAndExecuteWork(@TempDir Path tempDir) throws Exception {
        Path subDir = Files.createDirectory(tempDir.resolve("sub"));
        TerminalTool tool = new TerminalTool(tempDir, "", 15);

        Builder info = new Builder();
        info.parse(tool.info());
        assertEquals(true, info.get("success"));
        assertNotNull(info.get("os_name"));
        assertNotNull(info.get("shell"));

        Builder cdRes = new Builder();
        cdRes.parse(tool.cd("sub"));
        assertEquals(true, cdRes.get("success"));
        assertEquals(subDir.toRealPath().toString(), cdRes.get("cwd").toString());

        assertThrows(MCPException.class, () -> tool.cd("does-not-exist"));

        Builder execRes = new Builder();
        execRes.parse(tool.execute("echo hello-smart-terminal"));
        assertEquals(true, execRes.get("success"));
        assertEquals(0, Integer.parseInt(execRes.get("exit_code").toString()));
        assertTrue(execRes.get("stdout").toString().contains("hello-smart-terminal"));
        assertThrows(MCPException.class, () -> tool.execute("mkdir should-not-run"));
    }

    @Test
    void terminalCannotReadSensitiveFilesOrLeaveWorkspace(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve(".env"), "SECRET=value");
        TerminalTool tool = new TerminalTool(tempDir, "", 15);

        assertThrows(MCPException.class, () -> tool.cd(".."));
        assertThrows(MCPException.class, () -> tool.execute("cat .env"));
    }
}

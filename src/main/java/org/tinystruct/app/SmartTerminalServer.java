package org.tinystruct.app;

import org.tinystruct.app.tools.TerminalTool;
import org.tinystruct.mcp.MCPServer;

/**
 * SmartTerminal MCP Server — extends {@link MCPServer} and registers all
 * {@link TerminalTool} operations as MCP-callable tools.
 *
 * <p>Deploy this server the same way as any tinystruct MCPServer:</p>
 * <pre>
 *   bin/dispatcher start --import org.tinystruct.system.HttpServer \
 *       --import org.tinystruct.app.SmartTerminalServer
 * </pre>
 *
 * <h2>Registered MCP Tools</h2>
 * <ul>
 *   <li>{@code terminal/info}    — OS, shell, hostname, user, and working directory</li>
 *   <li>{@code terminal/cwd}     — current working directory</li>
 *   <li>{@code terminal/cd}      — change working directory</li>
 *   <li>{@code terminal/execute} — execute a shell command</li>
 * </ul>
 */
public class SmartTerminalServer extends MCPServer {

    @Override
    public void init() {
        super.init();
        this.registerTool(new TerminalTool());
    }

    @Override
    public String version() {
        return "1.0.0";
    }
}

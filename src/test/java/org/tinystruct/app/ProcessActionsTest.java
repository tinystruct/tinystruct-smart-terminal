package org.tinystruct.app;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tinystruct.app.SmartTerminal.ActionOutcome;
import org.tinystruct.data.component.Builders;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ProcessActionsTest {

    private PrintStream originalOut;
    private ByteArrayOutputStream captured;

    @BeforeEach
    void captureStdout() {
        originalOut = System.out;
        captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void restoreStdout() {
        System.setOut(originalOut);
    }

    private String screen() {
        return captured.toString(StandardCharsets.UTF_8).replaceAll("\u001b\\[[0-9;]*m", "");
    }

    @Test
    void extractActionJsonHandlesCaseInsensitiveAndLastBlock() {
        String response = "Example:\n```json\n{\"example\": 1}\n```\nNow running:\n```JSON\n[{\"action\":\"mcp\",\"tool\":\"terminal/cwd\"}]\n```\n";
        assertEquals("[{\"action\":\"mcp\",\"tool\":\"terminal/cwd\"}]", SmartTerminal.extractActionJson(response));
    }

    @Test
    void extractActionJsonHandlesUnclosedFenceAndNoFence() {
        assertNull(SmartTerminal.extractActionJson("Just plain text without any code block."));
        assertEquals("[{\"action\":\"mcp\"}]", SmartTerminal.extractActionJson("```json\n[{\"action\":\"mcp\"}]"));
    }

    @Test
    void malformedToolCallJsonIsShownToUserAndRetriesUpToLimit() {
        SmartTerminal terminal = new SmartTerminal();
        // Reproduces the unescaped inner quotes from PowerShell Expression={"{0:N2}" ...}
        String brokenResponse = "```json\n[\n"
                + "  {\"action\": \"mcp\", \"tool\": \"terminal/execute\", \"params\": {\"command\": \"Select-Object @{Name='Size';Expression={\"{0:N2}\" -f 1}}\"}}\n"
                + "]\n```";

        Builders history = new Builders();
        AtomicInteger retries = new AtomicInteger(0);

        // First retry: prints visible error, asks model to fix JSON, continues loop
        ActionOutcome first = terminal.processActions(brokenResponse, history, true, retries);
        assertTrue(first.shouldContinue());
        assertTrue(first.handledActionBlock());
        assertEquals(1, history.size());
        assertTrue(screen().contains("Failed to parse tool call JSON"), screen());

        // Exhaust remaining retries
        for (int i = 1; i < SmartTerminal.MAX_PARSE_RETRIES; i++) {
            ActionOutcome next = terminal.processActions(brokenResponse, history, true, retries);
            assertTrue(next.shouldContinue());
            assertTrue(next.handledActionBlock());
        }

        // Past retry limit: stops looping instead of spinning forever
        int historyBefore = history.size();
        ActionOutcome exhausted = terminal.processActions(brokenResponse, history, true, retries);
        assertFalse(exhausted.shouldContinue());
        assertTrue(exhausted.handledActionBlock());
        assertEquals(historyBefore, history.size());
    }

    @Test
    void nonActionJsonBlockIsRenderedInsteadOfSwallowed() {
        SmartTerminal terminal = new SmartTerminal();
        String dataResponse = "```json\n[{\"name\": \"file.txt\", \"size\": 42}]\n```";
        Builders history = new Builders();

        ActionOutcome outcome = terminal.processActions(dataResponse, history, true, new AtomicInteger(0));
        assertFalse(outcome.shouldContinue());
        assertTrue(outcome.handledActionBlock());
        assertEquals(0, history.size());
        assertTrue(screen().contains("\"file.txt\""), screen());
    }

    @Test
    void plainTextReturnsNoneOutcome() {
        SmartTerminal terminal = new SmartTerminal();
        Builders history = new Builders();

        ActionOutcome outcome = terminal.processActions("All done!", history, true, new AtomicInteger(0));
        assertEquals(ActionOutcome.NONE, outcome);
        assertEquals("", screen());
    }
}

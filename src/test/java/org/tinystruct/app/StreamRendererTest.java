package org.tinystruct.app;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class StreamRendererTest {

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

    private SmartTerminal.StreamRenderer renderer() {
        return new SmartTerminal().new StreamRenderer();
    }

    @Test
    void theLastLineIsPrintedEvenWithoutATrailingNewline() {
        SmartTerminal.StreamRenderer renderer = renderer();
        renderer.feed("Disk usage is at 42%.");

        assertEquals("", screen());
        renderer.finish();

        assertTrue(screen().contains("Disk usage is at 42%."), screen());
    }

    @Test
    void finishIsSafeToCallTwice() {
        SmartTerminal.StreamRenderer renderer = renderer();
        renderer.feed("hello");
        renderer.finish();
        renderer.finish();

        assertEquals(1, screen().split("hello", -1).length - 1);
    }

    @Test
    void aTurnThatOnlyCarriedAToolCallReportsRenderingNothing() {
        SmartTerminal.StreamRenderer renderer = renderer();
        renderer.feed("```json\n[{\"action\":\"mcp\",\"tool\":\"terminal/execute\",\"params\":{\"command\":\"pwd\"}}]\n```\n");
        renderer.finish();

        assertEquals("", screen());
        assertTrue(renderer.renderedNothing());
        assertTrue(renderer.suppressedToolCall());
    }

    @Test
    void proseContainingPipesIsPrintedAsProse() {
        SmartTerminal.StreamRenderer renderer = renderer();
        renderer.feed("Run ps | grep java | wc -l to count processes.\n");
        renderer.finish();

        String out = screen();
        assertTrue(out.contains("Run ps | grep java | wc -l to count processes."), out);
        assertFalse(out.contains("┌"), "must not be redrawn as a table: " + out);
    }

    @Test
    void aRealMarkdownTableIsDrawn() {
        SmartTerminal.StreamRenderer renderer = renderer();
        renderer.feed("| pid | name |\n| --- | --- |\n| 1234 | java |\n");
        renderer.finish();

        String out = screen();
        assertTrue(out.contains("1234"), out);
        assertTrue(out.contains("java"), out);
        assertTrue(out.contains("┌") || out.contains("│"), out);
    }
}

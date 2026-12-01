package org.tinystruct.app;

import org.junit.jupiter.api.Test;
import org.tinystruct.app.SmartTerminal.Completion;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The distinction between what the model said and why it said nothing.
 */
class CompletionTest {

    @Test
    void whatTheModelSaidIsNotAFailure() {
        Completion spoken = Completion.spoken("Here are your running processes.");

        assertFalse(spoken.failed());
        assertEquals("Here are your running processes.", spoken.text());
        assertNull(spoken.failure());
    }

    @Test
    void aFailureCarriesNoTextForTheConversation() {
        Completion failure = Completion.failed("API returned status 429: rate limited");

        assertTrue(failure.failed());
        assertEquals("", failure.text(),
                "an error must contribute nothing to the history sent back to the model");
        assertEquals("API returned status 429: rate limited", failure.failure());
    }

    @Test
    void anEmptyAnswerIsStillAnAnswerNotAFailure() {
        Completion empty = Completion.spoken("");

        assertFalse(empty.failed(), "the model answering with nothing is not a transport error");
        assertEquals("", empty.text());
    }

    @Test
    void aNullBodyIsNormalisedToEmptyText() {
        assertEquals("", Completion.spoken(null).text());
    }
}

package dev.utsvpn.android;

import static org.junit.Assert.*;
import org.junit.Test;

public class SuggestionsTest {
    @Test public void completesOnlyTheMissingSuffix() {
        assertTrue(Suggestions.forLine("(base) demo@server:~$ git st")
                .contains(new Suggestions.Match("git status", "atus ")));
        assertTrue(Suggestions.forLine("❯ nvi").contains(new Suggestions.Match("nvidia-smi", "dia-smi ")));
        assertTrue(Suggestions.forLine("demo% pyt").contains(new Suggestions.Match("python", "hon ")));
    }

    @Test public void noHistoryOrCommandsAreExecuted() {
        assertTrue(Suggestions.forLine("Password: ").isEmpty());
        assertTrue(Suggestions.forLine("demo@server:~$ ").isEmpty());
        assertTrue(Suggestions.forLine("$ cd /home").isEmpty());
        assertTrue(Suggestions.forLine("$ git status").isEmpty());
        for (var match : Suggestions.forLine("$ g")) {
            assertFalse(match.suffix().contains("\n"));
            assertFalse(match.suffix().contains("\r"));
        }
    }
}

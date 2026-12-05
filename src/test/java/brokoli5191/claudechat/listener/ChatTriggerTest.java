package brokoli5191.claudechat.listener;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ChatTriggerTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "claude",
                "Claude",
                "CLAUDE hilf mir",
                "hey claude was geht",
                "@Claude du",
                "claude, bist du da?",
                "frag mal claude.",
                "(claude)",
                "Claude ist langsam",
                "ey\nclaude",
                "claude!!!"
            })
    void triggers(String msg) {
        assertTrue(ChatTrigger.matches(msg), msg);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "Claudes",
                "Claudia",
                "claudechat",
                "claude_x",
                "claude2",
                "2claude",
                "_claude",
                "äclaude",
                "claudeä",
                "nichts hier",
                ""
            })
    void doesNotTrigger(String msg) {
        assertFalse(ChatTrigger.matches(msg), msg);
    }

    @Test
    void nullIsSafe() {
        assertFalse(ChatTrigger.matches(null));
    }
}

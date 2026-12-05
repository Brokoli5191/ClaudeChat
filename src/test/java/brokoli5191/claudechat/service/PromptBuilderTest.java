package brokoli5191.claudechat.service;

import static org.junit.jupiter.api.Assertions.*;

import brokoli5191.claudechat.model.Channel;
import brokoli5191.claudechat.mood.Mode;
import java.util.List;
import org.junit.jupiter.api.Test;

class PromptBuilderTest {

    @Test
    void systemHasCorePersonaAndNotes() {
        String s = PromptBuilder.buildSystem("core {server_version} and {server_version}\n", "26.3", "P\n", "");
        assertEquals("core 26.3 and 26.3\n\n# Persona\nP\n\n# Server notes\n", s);
    }

    @Test
    void answerPublicWithAllBlocks() {
        String t =
                PromptBuilder.buildUserTurn(
                        new PromptBuilder.Turn(
                                Mode.ANSWER,
                                0,
                                List.of("14:02 Max died: lava"),
                                List.of("<Max> wer hat meine truhe", "<Claude> ich nd"),
                                null,
                                "Max",
                                Channel.PUBLIC,
                                "claude du bist der beste"));
        assertEquals(
                "[mode: ANSWER]\n[recent events]\n14:02 Max died: lava\n[recent chat]\n"
                        + "<Max> wer hat meine truhe\n<Claude> ich nd\n[message from Max]\n"
                        + "claude du bist der beste",
                t);
    }

    @Test
    void emptyBlocksAreOmittedAndPrivateHidesChat() {
        String t =
                PromptBuilder.buildUserTurn(
                        new PromptBuilder.Turn(
                                Mode.DERAIL, 0, List.of(), List.of("<A> b"), null, "Max", Channel.PRIVATE, "hi"));
        assertEquals("[mode: DERAIL]\n[private message from Max]\nhi", t);
    }

    @Test
    void pleadShowsAttemptAndOriginalQuestion() {
        String t =
                PromptBuilder.buildUserTurn(
                        new PromptBuilder.Turn(
                                Mode.PLEAD,
                                2,
                                List.of(),
                                List.of(),
                                "claude wie bekomm ich netherite",
                                "Max",
                                Channel.PUBLIC,
                                "bitte"));
        assertEquals(
                "[mode: PLEAD, attempt 2]\n[original question] claude wie bekomm ich netherite\n"
                        + "[message from Max]\nbitte",
                t);
    }

    @Test
    void forcedYieldHasNoAttemptNumber() {
        String t =
                PromptBuilder.buildUserTurn(
                        new PromptBuilder.Turn(
                                Mode.FORCED_YIELD, 6, List.of(), List.of(), "q", "Max", Channel.PUBLIC, "m"));
        assertTrue(t.startsWith("[mode: FORCED_YIELD]\n[original question] q\n"));
    }
}

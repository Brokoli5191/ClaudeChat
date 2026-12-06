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
                                List.of("14:02 Max died: lava"),
                                List.of("<Max> wer hat meine truhe", "<Claude> ich nd"),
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
                                Mode.DERAIL, List.of(), List.of("<A> b"), "Max", Channel.PRIVATE, "hi"));
        assertEquals("[mode: DERAIL]\n[private message from Max]\nhi", t);
    }

    @Test
    void continueShowsTheModeAndNothingElseSpecial() {
        String t =
                PromptBuilder.buildUserTurn(
                        new PromptBuilder.Turn(
                                Mode.CONTINUE,
                                List.of(),
                                List.of("<Max> claude hallo", "<Claude> hi"),
                                "Max",
                                Channel.PUBLIC,
                                "und wie gehts"));
        assertEquals(
                "[mode: CONTINUE]\n[recent chat]\n<Max> claude hallo\n<Claude> hi\n"
                        + "[message from Max]\nund wie gehts",
                t);
        assertFalse(t.contains("[original question]"));
    }

    @Test
    void oversizedPromptDropsTheOldestPairsFirst() {
        String system = PromptBuilder.buildSystem("core", "26.3", "persona", "k".repeat(90_000));
        List<brokoli5191.claudechat.model.ChatTurn> history = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            history.add(new brokoli5191.claudechat.model.ChatTurn("q" + i + "x".repeat(8_000), "a" + i));
        }
        String userTurn = "[mode: ANSWER]\nhi";
        // 90k chars of notes = 30k tokens, every pair is about 2.7k tokens: all ten are 57k.
        assertTrue(PromptBuilder.estimateTokens(system, history, userTurn) > PromptBuilder.MAX_PROMPT_TOKENS);
        var kept = PromptBuilder.fitHistory(system, history, userTurn);
        assertTrue(kept.size() < 10 && !kept.isEmpty());
        assertTrue(PromptBuilder.estimateTokens(system, kept, userTurn) <= PromptBuilder.MAX_PROMPT_TOKENS);
        assertEquals(history.subList(10 - kept.size(), 10), kept, "the newest pairs stay");
        // One pair less would not have been needed.
        var oneMore = history.subList(10 - kept.size() - 1, 10);
        assertTrue(PromptBuilder.estimateTokens(system, oneMore, userTurn) > PromptBuilder.MAX_PROMPT_TOKENS);
    }

    @Test
    void smallPromptKeepsTheWholeHistory() {
        var history = List.of(new brokoli5191.claudechat.model.ChatTurn("a", "b"));
        assertEquals(history, PromptBuilder.fitHistory("sys", history, "turn"));
    }

    @Test
    void hugeKnowledgeDropsAllHistoryButStillBuilds() {
        String system = "k".repeat(200_000);
        var history = List.of(new brokoli5191.claudechat.model.ChatTurn("a", "b"));
        assertTrue(PromptBuilder.fitHistory(system, history, "turn").isEmpty());
    }
}

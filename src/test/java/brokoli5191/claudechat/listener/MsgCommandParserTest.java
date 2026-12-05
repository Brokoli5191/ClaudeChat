package brokoli5191.claudechat.listener;

import static org.junit.jupiter.api.Assertions.*;

import brokoli5191.claudechat.listener.MsgCommandParser.Kind;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MsgCommandParserTest {

    private static final Set<String> MSG = Set.of("msg", "tell", "w");
    private static final Set<String> REPLY = Set.of("r", "reply");

    private static java.util.Optional<MsgCommandParser.Parsed> p(String s) {
        return MsgCommandParser.parse(s, MSG, REPLY);
    }

    @Test
    void msgToClaude() {
        var r = p("/msg Claude hallo du").orElseThrow();
        assertEquals(Kind.MSG, r.kind());
        assertTrue(r.targetsClaude());
        assertEquals("hallo du", r.message());
    }

    @Test
    void allAliasesAndVanillaPrefix() {
        for (String l : new String[] {"msg", "tell", "w", "minecraft:msg", "minecraft:tell", "minecraft:w", "MSG", "Minecraft:W"}) {
            var r = p("/" + l + " claude hi").orElseThrow();
            assertTrue(r.targetsClaude(), l);
            assertEquals("hi", r.message());
        }
    }

    @Test
    void targetCaseInsensitive() {
        assertTrue(p("/w CLAUDE x").orElseThrow().targetsClaude());
        assertTrue(p("/w cLaUdE x").orElseThrow().targetsClaude());
    }

    @Test
    void otherTargetIsNotClaude() {
        var r = p("/msg Steve hi").orElseThrow();
        assertFalse(r.targetsClaude());
        assertEquals("Steve", r.target());
        assertFalse(p("/msg Claudia hi").orElseThrow().targetsClaude());
        assertFalse(p("/msg claude2 hi").orElseThrow().targetsClaude());
    }

    @Test
    void emptyMessage() {
        assertEquals("", p("/msg Claude").orElseThrow().message());
        assertEquals("", p("/msg Claude   ").orElseThrow().message());
        var r = p("/msg").orElseThrow();
        assertEquals("", r.target());
        assertFalse(r.targetsClaude());
    }

    @Test
    void extraWhitespaceAndNoSlash() {
        var r = p("  /msg   Claude    a  b ").orElseThrow();
        assertEquals("a  b", r.message());
        assertTrue(p("msg claude x").isPresent());
    }

    @Test
    void reply() {
        for (String l : new String[] {"r", "reply", "minecraft:r", "R"}) {
            var r = p("/" + l + " ok").orElseThrow();
            assertEquals(Kind.REPLY, r.kind());
            assertEquals("ok", r.message());
        }
        assertEquals("", p("/r").orElseThrow().message());
    }

    @Test
    void unrelatedCommands() {
        assertTrue(p("/home").isEmpty());
        assertTrue(p("/msgx claude hi").isEmpty());
        assertTrue(p("/essentials:msg claude hi").isEmpty());
        assertTrue(p("/").isEmpty());
        assertTrue(p("").isEmpty());
        assertTrue(MsgCommandParser.parse(null, MSG, REPLY).isEmpty());
    }

    @Test
    void respectsConfiguredAliases() {
        assertTrue(MsgCommandParser.parse("/dm claude x", Set.of("dm"), REPLY).isPresent());
        assertTrue(MsgCommandParser.parse("/msg claude x", Set.of("dm"), REPLY).isEmpty());
    }
}

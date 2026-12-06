package brokoli5191.claudechat.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class NameMentionTest {

    private static boolean m(String text, String self, String... names) {
        return NameMention.mentionsOther(text, self, List.of(names));
    }

    @Test
    void wholeWordCaseInsensitive() {
        assertTrue(m("hey max komm", "Eva", "Max"));
        assertTrue(m("MAX!", "Eva", "Max"));
        assertTrue(m("max", "Eva", "Max"));
    }

    @Test
    void underscoreNamesMatch() {
        assertTrue(m("frag _sanax mal", "Eva", "_Sanax"));
        assertFalse(m("frag sanax mal", "Eva", "_Sanax"), "the underscore is part of the name");
    }

    @Test
    void neighbouringLettersDigitsOrUnderscoresMeanNoMatch() {
        assertFalse(m("maxi kommt", "Eva", "Max"));
        assertFalse(m("pomax", "Eva", "Max"));
        assertFalse(m("max2", "Eva", "Max"));
        assertFalse(m("max_", "Eva", "Max"));
        assertTrue(m("max, komm", "Eva", "Max"));
        assertTrue(m("(max)", "Eva", "Max"));
    }

    @Test
    void ownNameIsNotAnotherPlayer() {
        assertFalse(m("ich bin max", "max", "Max", "Anna"));
        assertTrue(m("ich bin max und anna auch", "Max", "Max", "Anna"));
    }

    @Test
    void regexCharactersInNamesAreLiteral() {
        assertTrue(m("hi a.b", "Eva", "a.b"));
        assertFalse(m("hi axb", "Eva", "a.b"));
    }

    @Test
    void nothingToMatch() {
        assertFalse(m("", "Eva", "Max"));
        assertFalse(m("hallo", "Eva"));
        assertFalse(NameMention.mentionsOther(null, "Eva", List.of("Max")));
    }
}

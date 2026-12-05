package brokoli5191.claudechat.mood;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ControlTagsTest {

    @Test
    void yieldLineIsDetectedAndRemoved() {
        var p = ControlTags.parse("<<yield>>\nja gut\nweil du so nett bist");
        assertTrue(p.yield());
        assertEquals("ja gut\nweil du so nett bist", p.text());
    }

    @Test
    void noYieldMeansNoFlag() {
        var p = ControlTags.parse("nein");
        assertFalse(p.yield());
        assertEquals("nein", p.text());
    }

    @Test
    void yieldInTheMiddleIsStrippedButDoesNotCount() {
        var p = ControlTags.parse("hm\n<<yield>>\nok");
        assertFalse(p.yield());
        assertEquals("hm\n\nok", p.text());
    }

    @Test
    void anyControlTagIsRemoved() {
        var p = ControlTags.parse("<<mood:grumpy>>ok <<x>>lol");
        assertEquals("ok lol", p.text());
        assertFalse(p.text().contains("<<"));
    }

    @Test
    void ordinaryAngleBracketsStay() {
        assertEquals("a <b> c", ControlTags.parse("a <b> c").text());
    }
}

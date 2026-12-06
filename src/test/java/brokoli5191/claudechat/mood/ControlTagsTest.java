package brokoli5191.claudechat.mood;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class ControlTagsTest {

    @Test
    void skipIsDetectedAnywhereAndRemoved() {
        var p = ControlTags.parse("<<skip>>");
        assertTrue(p.skip());
        assertEquals("", p.text());
        p = ControlTags.parse("hm\n<<SKIP>>\nok");
        assertTrue(p.skip());
        assertEquals("hm\n\nok", p.text());
        p = ControlTags.parse("jo <<skip>> lol");
        assertTrue(p.skip());
        assertEquals("jo  lol", p.text());
    }

    @Test
    void noSkipMeansNoFlag() {
        var p = ControlTags.parse("nein");
        assertFalse(p.skip());
        assertEquals("nein", p.text());
        assertFalse(ControlTags.parse(null).skip());
    }

    @Test
    void yieldIsJustAnotherTagNow() {
        var p = ControlTags.parse("<<yield>>\nja gut");
        assertFalse(p.skip());
        assertEquals("ja gut", p.text());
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

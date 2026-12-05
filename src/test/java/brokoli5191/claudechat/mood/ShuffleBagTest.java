package brokoli5191.claudechat.mood;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ShuffleBagTest {

    @Test
    void everyItemOncePerPassAndNoRepeatAtTheSeam() {
        List<String> items = List.of("a", "b", "c", "d", "e");
        for (long seed = 0; seed < 200; seed++) {
            ShuffleBag<String> bag = new ShuffleBag<>(items, new Random(seed));
            List<String> drawn = new ArrayList<>();
            for (int i = 0; i < items.size() * 20; i++) drawn.add(bag.next());
            for (int pass = 0; pass < 20; pass++) {
                var slice = drawn.subList(pass * 5, pass * 5 + 5);
                assertEquals(new HashSet<>(items), new HashSet<>(slice), "seed " + seed);
            }
            for (int i = 1; i < drawn.size(); i++) {
                assertNotEquals(drawn.get(i - 1), drawn.get(i), "seed " + seed + " at " + i);
            }
        }
    }

    @Test
    void singleItemRepeatsAndEmptyBagThrows() {
        ShuffleBag<String> one = new ShuffleBag<>(List.of("x"), new Random(1));
        assertEquals("x", one.next());
        assertEquals("x", one.next());
        ShuffleBag<String> none = new ShuffleBag<>(List.of(), new Random(1));
        assertTrue(none.isEmpty());
        assertThrows(IllegalStateException.class, none::next);
    }

    @Test
    void duplicateValuesDoNotLoop() {
        ShuffleBag<String> bag = new ShuffleBag<>(List.of("a", "a", "b"), new Random(3));
        for (int i = 0; i < 30; i++) assertNotNull(bag.next());
    }

    @Test
    void linePoolUsesTheBag() {
        LinePool pool = new LinePool(List.of("1", "2", "3"), new Random(5));
        var seen = new HashSet<String>();
        for (int i = 0; i < 3; i++) seen.add(pool.next("x"));
        assertEquals(3, seen.size());
    }
}

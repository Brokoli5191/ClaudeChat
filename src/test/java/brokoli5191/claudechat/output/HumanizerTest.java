package brokoli5191.claudechat.output;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import brokoli5191.claudechat.config.PluginConfig;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class HumanizerTest {

    private static Humanizer make(double lower, double period, double typo, long seed, List<String> online) {
        return new Humanizer(
                new PluginConfig.Humanize(true, lower, period, typo, 0.0), new Random(seed), () -> online);
    }

    @Test
    void lowercasesAndStripsFinalPeriod() {
        Humanizer h = make(1.0, 1.0, 0.0, 1, List.of());
        assertEquals("hallo welt", h.humanize("Hallo Welt."));
        assertEquals("wirklich?", h.humanize("Wirklich?"));
        assertEquals("na!", h.humanize("Na!"));
        assertEquals("warte...", h.humanize("Warte..."));
    }

    @Test
    void shoutingStaysUppercase() {
        Humanizer h = make(1.0, 1.0, 0.0, 1, List.of());
        assertEquals("NEIN DANKE", h.humanize("NEIN DANKE"));
        assertEquals("ok", h.humanize("OK"));
    }

    @Test
    void disabledChangesNothing() {
        Humanizer h =
                new Humanizer(
                        new PluginConfig.Humanize(false, 1.0, 1.0, 1.0, 1.0), new Random(1), List::of);
        assertEquals("Hallo Welt.", h.humanize("Hallo Welt."));
    }

    @Test
    void zeroChancesChangeNothing() {
        Humanizer h = make(0.0, 0.0, 0.0, 1, List.of());
        assertEquals("Hallo Welt.", h.humanize("Hallo Welt."));
    }

    @Test
    void typoHitsAnEligibleWordAndKeepsFirstLetter() {
        String line = "das ist wirklich komisch gerade";
        boolean changed = false;
        for (long seed = 0; seed < 200; seed++) {
            String r = make(0.0, 0.0, 1.0, seed, List.of()).humanize(line);
            if (!r.equals(line)) changed = true;
            String[] in = line.split(" ");
            String[] out = r.split(" ");
            assertEquals(in.length, out.length);
            int diffWords = 0;
            for (int i = 0; i < in.length; i++) {
                assertEquals(in[i].charAt(0), out[i].charAt(0), r);
                if (!in[i].equals(out[i])) diffWords++;
            }
            assertTrue(diffWords <= 1, r);
        }
        assertTrue(changed);
    }

    @Test
    void neverTouchesDigitsShortWordsTagsOrOnlinePlayers() {
        // every word is either too short, has a digit, has a tag char, or is a player name
        String line = "bei x 120 y64 z-30 <bold>hallo</bold> a:b _Sanax ok ja";
        List<String> online = List.of("_Sanax");
        for (long seed = 0; seed < 2000; seed++) {
            String r = make(0.0, 0.0, 1.0, seed, online).humanize(line);
            assertEquals(line, r);
        }
    }

    @Test
    void playerNameWithPunctuationIsProtected() {
        String line = "ja Brokoli5191, Steve! ok ja";
        for (long seed = 0; seed < 500; seed++) {
            String r = make(0.0, 0.0, 1.0, seed, List.of("Steve", "Brokoli5191")).humanize(line);
            assertEquals(line, r);
        }
    }

    @Test
    void numbersStayIntactInMixedLine() {
        String line = "gehe auf hoehe 15 bei 120 und 1,5 mal";
        for (long seed = 0; seed < 500; seed++) {
            String r = make(0.0, 0.0, 1.0, seed, List.of()).humanize(line);
            assertTrue(r.contains(" 15 "), r);
            assertTrue(r.contains(" 120 "), r);
            assertTrue(r.contains("1,5"), r);
        }
    }

    @Test
    void typoVariantDistributionRoughlyMatches() {
        String line = "das ist wirklich komisch gerade";
        int neighborOrSwapOrOmitOrDouble = 0;
        int longer = 0;
        int shorter = 0;
        int same = 0;
        int n = 4000;
        for (int seed = 0; seed < n; seed++) {
            String r = make(0.0, 0.0, 1.0, seed, List.of()).humanize(line);
            if (r.equals(line)) continue;
            neighborOrSwapOrOmitOrDouble++;
            if (r.length() > line.length()) longer++;
            else if (r.length() < line.length()) shorter++;
            else same++;
        }
        assertTrue(neighborOrSwapOrOmitOrDouble > n * 0.95);
        // double = 10 %, omit = 20 %, neighbor + swap = 70 %
        assertEquals(0.10, longer / (double) n, 0.03);
        assertEquals(0.20, shorter / (double) n, 0.03);
        assertEquals(0.70, same / (double) n, 0.04);
    }

    @Test
    void linesWithFewerThanFourWordsNeverGetATypo() {
        // Every word is eligible on its own, only the line is too short.
        for (String line : new String[] {"wirklich", "wirklich komisch", "wirklich komisch gerade"}) {
            for (long seed = 0; seed < 500; seed++) {
                assertEquals(line, make(0.0, 0.0, 1.0, seed, List.of()).humanize(line), line);
            }
        }
    }

    @Test
    void aLineOfExactlyFourWordsCanGetATypo() {
        String line = "wirklich komisch gerade heute";
        boolean changed = false;
        for (long seed = 0; seed < 200; seed++) {
            if (!make(0.0, 0.0, 1.0, seed, List.of()).humanize(line).equals(line)) changed = true;
        }
        assertTrue(changed);
    }

    @Test
    void typoRateFollowsTheChanceWithASeededRandom() {
        java.util.random.RandomGenerator rng = new Random(2026);
        Humanizer h =
                new Humanizer(new PluginConfig.Humanize(true, 0.0, 0.0, 0.04, 0.0), (Random) rng, () -> List.of());
        String line = "das ist wirklich komisch gerade";
        int n = 50_000;
        int typos = 0;
        for (int i = 0; i < n; i++) {
            if (!h.humanize(line).equals(line)) typos++;
        }
        assertEquals(0.04, typos / (double) n, 0.005);
    }

    @Test
    void sameSeedIsReproducible() {
        String a = make(0.95, 1.0, 0.5, 42, List.of()).humanize("Das ist wirklich sehr komisch.");
        String b = make(0.95, 1.0, 0.5, 42, List.of()).humanize("Das ist wirklich sehr komisch.");
        assertEquals(a, b);
        assertNotEquals("", a);
    }

    // ---- roman enchantment levels (spec 4) ----

    private static String h(String in) {
        return make(1.0, 0.0, 0.0, 1, List.of()).humanize(in);
    }

    @Test
    void romanLevelsAfterEnchantmentNamesBecomeDigits() {
        assertEquals("fortune 3", h("fortune iii"));
        assertEquals("fortune 3", h("Fortune III"));
        assertEquals("efficiency 5 und fortune 3", h("efficiency v und fortune iii"));
        assertEquals("feather falling 4", h("feather falling iv"));
        assertEquals("glück des meeres 3", h("glück des meeres iii"));
        assertEquals("glück 1", h("Glück I"));
        assertEquals("sharpness 10", h("sharpness x"));
        assertEquals("schutz 5 auf allem", h("Schutz V auf allem"));
    }

    @Test
    void singleLettersOutsideEnchantmentNamesStay() {
        assertEquals("ich bin x", h("ich bin x"));
        assertEquals("v", h("v"));
        assertEquals("i think so", h("i think so"));
        assertEquals("fortune x2", h("fortune x2"));
        assertEquals("fortune und x", h("fortune und x"));
    }

    @Test
    void iiIiiAndIvChangeEverywhereButNotInsideWords() {
        assertEquals("level 2 und 3 und 4", h("level ii und iii und iv"));
        assertEquals("weltkrieg 2", h("Weltkrieg II"));
        assertEquals("ivy", h("ivy"));
        assertEquals("civil", h("civil"));
        assertEquals("(2)", h("(ii)"));
    }

    @Test
    void romanLevelsAreConvertedBeforeLowercasingAndEvenWithoutLowercasing() {
        Humanizer keep = make(0.0, 0.0, 0.0, 1, List.of());
        assertEquals("Fortune 3 ist gut", keep.humanize("Fortune III ist gut"));
    }

    // ---- trailing lol / xd / haha (fix-6) ----

    private static Humanizer lol(double chance, Random random) {
        return new Humanizer(
                new PluginConfig.Humanize(true, 0.0, 0.0, 0.0, chance), random, () -> List.of());
    }

    @Test
    void trailingLolIsStrippedWithChanceOne() {
        Humanizer h = lol(1.0, new Random(1));
        assertEquals("x", h.humanize("x lol"));
        assertEquals("x", h.humanize("x LOL!"));
        assertEquals("das ist krass", h.humanize("das ist krass XD"));
        assertEquals("ja", h.humanize("ja Lol"));
        assertEquals("ja", h.humanize("ja haha..."));
        assertEquals("ja", h.humanize("ja   xd?!"));
    }

    @Test
    void trailingLolStaysWithChanceZero() {
        Humanizer h = lol(0.0, new Random(1));
        assertEquals("x lol", h.humanize("x lol"));
        assertEquals("x LOL!", h.humanize("x LOL!"));
    }

    @Test
    void aLineOfOnlyTheTokenStaysUnchanged() {
        Humanizer h = lol(1.0, new Random(1));
        assertEquals("lol", h.humanize("lol"));
        assertEquals("XD!", h.humanize("XD!"));
        assertEquals("haha", h.humanize("haha"));
    }

    @Test
    void otherWordsAndMiddlePositionsAreUntouched() {
        Humanizer h = lol(1.0, new Random(1));
        assertEquals("x lolz", h.humanize("x lolz"));
        assertEquals("haha das war gut", h.humanize("haha das war gut"));
        assertEquals("ja haha und dann", h.humanize("ja haha und dann"));
        assertEquals("a xdd", h.humanize("a xdd"));
    }

    @Test
    void trailingLolRollIsDeterministicWithTheInjectedRandom() {
        // Random(0).nextDouble() is about 0.73: chance 0.8 strips, chance 0.5 keeps.
        assertEquals("x", lol(0.8, new Random(0)).humanize("x lol"));
        assertEquals("x lol", lol(0.5, new Random(0)).humanize("x lol"));
    }

    @Test
    void trailingLolRateFollowsTheChance() {
        Humanizer h = lol(0.8, new Random(7));
        int n = 20_000;
        int stripped = 0;
        for (int i = 0; i < n; i++) if (h.humanize("ja lol").equals("ja")) stripped++;
        assertEquals(0.8, stripped / (double) n, 0.02);
    }

    @Test
    void trailingLolIsKeptWhenTheHumanizerIsDisabled() {
        Humanizer h =
                new Humanizer(
                        new PluginConfig.Humanize(false, 1.0, 1.0, 1.0, 1.0), new Random(1), List::of);
        assertEquals("x lol", h.humanize("x lol"));
    }

    @Test
    void poolLinesKeepTheirTrailingLol() {
        Humanizer h = lol(1.0, new Random(1));
        assertEquals("ja lol", h.humanizePool("ja lol"));
        assertEquals("ja", h.humanize("ja lol"));
    }

    @Test
    void linesWithoutTheTokenDrawNoRandomNumberForIt() {
        Random a = new Random(5);
        Random b = new Random(5);
        lol(1.0, a).humanize("ganz normal");
        b.nextDouble(); // the lowercase roll, the only one this line draws
        assertEquals(b.nextDouble(), a.nextDouble());
    }
}

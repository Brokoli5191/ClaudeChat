package brokoli5191.claudechat.output;

import java.util.List;

/**
 * Vanilla enchantment names that can carry a level, for {@link RomanLevels}. English names are
 * the {@code enchantment.minecraft.*} values of en_us.json in the Paper 26.3 server jar (44 keys,
 * 43 distinct names; "Sweeping Edge" has two keys). The two curses (Binding, Vanishing) are left
 * out: they have no level. 41 names remain.
 */
final class EnchantmentNames {

    private EnchantmentNames() {}

    static final List<String> ENGLISH =
            List.of(
                    "Aqua Affinity",
                    "Bane of Arthropods",
                    "Blast Protection",
                    "Breach",
                    "Channeling",
                    "Density",
                    "Depth Strider",
                    "Efficiency",
                    "Feather Falling",
                    "Fire Aspect",
                    "Fire Protection",
                    "Flame",
                    "Fortune",
                    "Frost Walker",
                    "Impaling",
                    "Infinity",
                    "Knockback",
                    "Looting",
                    "Loyalty",
                    "Luck of the Sea",
                    "Lunge",
                    "Lure",
                    "Mending",
                    "Multishot",
                    "Piercing",
                    "Power",
                    "Projectile Protection",
                    "Protection",
                    "Punch",
                    "Quick Charge",
                    "Respiration",
                    "Riptide",
                    "Sharpness",
                    "Silk Touch",
                    "Smite",
                    "Soul Speed",
                    "Sweeping Edge",
                    "Swift Sneak",
                    "Thorns",
                    "Unbreaking",
                    "Wind Burst");

    /**
     * German vanilla names, written from memory: de_de.json was not reachable. UNVERIFIED, check in
     * a German client (docs/TESTPLAN.md). Same order as {@link #ENGLISH}.
     */
    static final List<String> GERMAN_UNVERIFIED =
            List.of(
                    "Wasseraffinität",
                    "Nemesis der Gliederfüßer",
                    "Explosionsschutz",
                    "Durchbruch",
                    "Entladung",
                    "Dichte",
                    "Wasserläufer",
                    "Effizienz",
                    "Federfall",
                    "Verbrennung",
                    "Feuerschutz",
                    "Flamme",
                    "Glück",
                    "Frostläufer",
                    "Pfählung",
                    "Unendlichkeit",
                    "Rückstoß",
                    "Plünderung",
                    "Treue",
                    "Glück des Meeres",
                    "Vorstoß",
                    "Köder",
                    "Reparatur",
                    "Mehrfachschuss",
                    "Durchschuss",
                    "Stärke",
                    "Schusssicher",
                    "Schutz",
                    "Schlag",
                    "Schnellladen",
                    "Atmung",
                    "Sog",
                    "Schärfe",
                    "Behutsamkeit",
                    "Bann",
                    "Seelenläufer",
                    "Schwungkraft",
                    "Schnelles Schleichen",
                    "Dornen",
                    "Haltbarkeit",
                    "Windstoß");
}

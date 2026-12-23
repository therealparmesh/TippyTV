package com.parmesh.livetv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class ChannelsTest {
    @Test
    public void searchSupportsAccentsNumbersAndFavorites() {
        var featured = new Channels.Channel("news", "Télé Québec", "73.2", false, false, List.of());
        var substring =
                new Channels.Channel("id140", "Channel 140", "140", false, false, List.of());
        var numbered = new Channels.Channel("id40", "Channel 40", "40", false, false, List.of());
        var all = List.of(substring, featured, numbered);
        assertEquals(
                List.of(featured), Channels.filter(all, Set.of("news"), true, "", "quebec tele"));
        assertEquals(featured, Channels.filter(all, Set.of(), false, "", "73.2").get(0));
        assertEquals(List.of(numbered, substring), Channels.filter(all, Set.of(), false, "", "40"));
        assertSame(all, Channels.filter(all, Set.of(), false, "", " "));
        assertTrue(Channels.filter(all, Set.of(), true, "", "quebec").isEmpty());
    }

    @Test
    public void exactNumberRankingNormalizesPaddingAndCase() {
        var partial = new Channels.Channel("sub", "Channel 17A", "17A", false, false, List.of());
        var exact = new Channels.Channel("exact", "Local Seven", " 7A ", false, false, List.of());
        var all = List.of(partial, exact);
        assertEquals(List.of(exact, partial), Channels.filter(all, Set.of(), false, "", "7a"));
        assertEquals(List.of(exact, partial), Channels.filter(all, Set.of(), false, "", " 7A "));
    }

    @Test
    public void jumpsUseFilteredIndicesAndClampAtBoundaries() {
        var channels =
                List.of(
                        new Channels.Channel("1", "Élan", "", false, false, List.of()),
                        new Channels.Channel("2", "  Beta News", "", false, false, List.of("News")),
                        new Channels.Channel("3", "# Seven", "", false, false, List.of()),
                        new Channels.Channel(
                                "4",
                                "Beta Weather",
                                "",
                                false,
                                false,
                                List.of("Local", "Weather")));
        assertEquals(
                List.of("#", "B", "E"), new ArrayList<>(Channels.jumpTargets(channels).keySet()));
        assertEquals(Integer.valueOf(0), Channels.jumpTargets(channels).get("E"));
        assertEquals(Integer.valueOf(1), Channels.jumpTargets(channels).get("B"));
        var filtered = Channels.filter(channels, Set.of(), false, "Local", "beta");
        assertEquals(Integer.valueOf(0), Channels.jumpTargets(filtered).get("B"));
        assertEquals(0, Channels.indexOf(filtered, "4"));
        assertEquals(-1, Channels.indexOf(filtered, "2"));
        assertEquals(3, Channels.jumpPage(1, channels.size(), Integer.MAX_VALUE));
        assertEquals(0, Channels.jumpPage(0, channels.size(), -50));
        assertEquals(0, Channels.jumpPage(10, 0, 50));
    }

    @Test
    public void programBoundariesAndMalformedTimes() {
        var a = new Channels.Program("First", 10, 20, "");
        var b = new Channels.Program("Second", 20, 40, "");
        var schedule = Channels.sortedPrograms(new ArrayList<>(List.of(b, a)));
        assertEquals(a, Channels.now(schedule, 19));
        assertEquals(b, Channels.now(schedule, 20));
        assertEquals(b, Channels.next(schedule, 19));
        assertNull(Channels.now(schedule, 40));
        assertEquals(-1, Channels.timestamp("invalid"));
        assertEquals(0, Channels.timestamp("1970-01-01T00:00:00Z"));
        assertEquals(1_000, Channels.timestamp("1970-01-01T01:00:01+01:00"));
    }

    @Test
    public void adultGroupMatchesDelimitersAndSpacesWithoutFalsePositives() {
        for (String match :
                List.of(
                        "Adult",
                        "Adult Movies",
                        "US Adult",
                        "FOR ADULTS",
                        "Adults Only",
                        "HD;XXX",
                        "XXX Channels",
                        "VIP 18+",
                        "18+")) {
            assertTrue(match, Channels.adultGroup(match));
        }
        for (String safe : List.of("News", "Local", "Movies", "Adulthood", "Sports 18")) {
            assertFalse(safe, Channels.adultGroup(safe));
        }
    }
}

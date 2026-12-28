package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public class StartPinsTest {
    private static StartMenuEntry app(int profile, String name) {
        return StartMenuEntry.app(new AppItem(new AppProfile(profile, profile), name, name,
                true, "", null, AppLaunchTarget.packageDefault(name)));
    }

    @Test public void pinsDoNotIntroduceEntriesOrMixProfilesOrDisturbAlphabeticalGroups() {
        var a = app(0, "example.a");
        var b = app(0, "example.b");
        var work = app(10, "example.b");
        var c = app(0, "example.c");
        var original = List.of(a, b, work, c);
        var pins = Set.of(StartPins.key(c), StartPins.key(work), StartPins.key(app(0, "example.absent")));
        assertSame(original, StartPins.ordered(original, Set.of()));
        assertEquals(List.of(work, c, a, b), StartPins.ordered(original, pins));
        assertEquals(List.of(a, b), StartPins.ordered(List.of(a, b), pins));
        assertEquals(List.of(a, b, work, c), original);
    }
}

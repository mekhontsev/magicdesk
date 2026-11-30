package io.github.mekhontsev.magicdesk;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class LauncherProfilesTest {
    @Test public void identicalPackagesKeepSeparateStartKeysAndDoNotEnterLocalTaskActions() {
        final var owner = new AppProfile(0, 0);
        final var work = new AppProfile(10, 24);
        final var component = AppLaunchTarget.explicit("test.calculator", "test.calculator.Main", "android.intent.action.MAIN");
        final var personalApp = new AppItem(owner, "Calculator", component.packageName, false, "", null, component);
        final var workApp = new AppItem(work, "Calculator", component.packageName, false, "", null, component);
        final var entries = ApplicationCatalog.ProfileEntries.split(List.of(workApp, personalApp), owner);
        assertEquals(List.of(personalApp), entries.local());
        assertEquals(1, entries.other().size());
        assertSame(workApp, entries.other().get(0).app);
        assertNotEquals(StartMenuEntry.app(personalApp).stableKey(), entries.other().get(0).stableKey());
        assertNull(LauncherAppRepository.findApplication(entries.local(), workApp.identity));
    }
}

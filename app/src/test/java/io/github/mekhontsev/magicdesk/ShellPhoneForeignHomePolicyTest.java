package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Set;
import org.junit.Test;

public final class ShellPhoneForeignHomePolicyTest {
    private static final String MAIN = "android.intent.action.MAIN";
    private static final Set<String> HOME = Set.of("android.intent.category.HOME");
    private static final String OWN = "io.github.mekhontsev.magicdesk";

    @Test public void blocksAnotherPackagesHomeOnlyWhilePhoneDesktopIsConfigured() {
        // Firmware Home key and gesture start their own launcher by component.
        assertTrue(ShellPhoneForeignHomePolicy.shouldBlock(true, MAIN, HOME, "com.android.launcher", OWN));
        assertFalse(ShellPhoneForeignHomePolicy.shouldBlock(false, MAIN, HOME, "com.android.launcher", OWN));
    }

    @Test public void keepsMagicDeskHomeAndOrdinaryStarts() {
        assertFalse(ShellPhoneForeignHomePolicy.shouldBlock(true, MAIN, HOME, OWN, OWN));
        assertFalse(ShellPhoneForeignHomePolicy.shouldBlock(true, MAIN,
                Set.of("android.intent.category.LAUNCHER"), "com.android.settings", OWN));
        assertFalse(ShellPhoneForeignHomePolicy.shouldBlock(true, "android.intent.action.VIEW", HOME, "com.example", OWN));
        assertFalse(ShellPhoneForeignHomePolicy.shouldBlock(true, MAIN, null, "com.android.launcher", OWN));
        assertFalse(ShellPhoneForeignHomePolicy.shouldBlock(true, MAIN, HOME, null, OWN));
    }

    @Test public void secondaryHomeIsLeftToTheSecondaryPolicy() {
        assertFalse(ShellPhoneForeignHomePolicy.shouldBlock(true, MAIN,
                Set.of("android.intent.category.SECONDARY_HOME"), "com.android.launcher", OWN));
    }
}

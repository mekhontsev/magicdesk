package io.github.mekhontsev.magicdesk;

import static io.github.mekhontsev.magicdesk.SystemSettingSwitch.Value.*;
import static org.junit.Assert.*;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

public final class RoutedKeyboardTest {
    static final String SESSION = """
            static class RuntimeInputCoordinator {
                static boolean physical;
                static boolean hasPhysicalKeyboard() { return physical; }
            }
            static class Keyboard {
                boolean borrowed;
                interface Request {void show() throws IOException;}
                void show(boolean physical, java.util.function.BooleanSupplier valid, Request request) throws IOException {
                    if (!valid.getAsBoolean()) throw new IOException("superseded");
                    request.show();
                    borrowed = physical;
                }
                void release() throws IOException { borrowed = false; }
            }
            final Keyboard mKeyboard=new Keyboard();
            """;

    @Test public void ordinaryShowAndStaleRequestsNeverAccessSettings() throws Exception {
        var state = new SettingFixture<>(OFF);
        var keyboard = new RoutedKeyboard(state.open());
        keyboard.show(false, () -> true, () -> {});
        assertThrows(IOException.class, () -> keyboard.show(true, () -> false, () -> fail("stale")));
        keyboard.release();
        assertEquals(0, state.reads);
        assertTrue(state.writes.isEmpty());
    }

    @Test public void alreadyAllowedIsNotOwnedEvenIfUserDisablesIt() throws Exception {
        var state = new SettingFixture<>(ON);
        var keyboard = new RoutedKeyboard(state.open());
        keyboard.show(true, () -> true, () -> {});
        assertNull(state.record);
        state.current = OFF;
        keyboard.release();
        assertEquals(OFF, state.current);
        assertTrue(state.writes.isEmpty());
    }

    @Test public void onlyOneWritePerRouteAndNoImplicitTransfer() throws Exception {
        var state = new SettingFixture<>(ABSENT);
        var setting = state.open();
        var keyboard = new RoutedKeyboard(setting);
        keyboard.show(true, () -> true, () -> assertEquals(ON, state.current));
        int reads = state.reads;
        keyboard.show(true, () -> true, () -> assertEquals(ON, state.current));
        assertEquals(reads, state.reads);
        keyboard.release();
        keyboard.release();
        keyboard.show(false, () -> true, () -> assertEquals(ABSENT, state.current));
        assertEquals(List.of(ON, ABSENT), state.writes);
        assertFalse(state.observing);
    }

    @Test public void failureOrRetargetDuringWriteRollsBackBeforeReply() throws Exception {
        for (int validChecks : List.of(1, 2, 3)) {
            var state = new SettingFixture<>(OFF);
            var keyboard = new RoutedKeyboard(state.open());
            var checks = new AtomicInteger(validChecks);
            var dispatched = new AtomicInteger();
            assertThrows(IOException.class, () -> keyboard.show(true, () -> checks.getAndDecrement() > 0, () -> {
                dispatched.incrementAndGet();
                if (validChecks == 3) throw new IOException("no focused window");
            }));
            assertEquals(validChecks == 1 ? 0 : 1, dispatched.get());
            assertEquals(List.of(ON, OFF), state.writes);
            assertNull(state.record);
        }
    }

    @Test public void oldCleanupAndRecoveryCannotReleaseALiveReplacement() throws Exception {
        var state = new SettingFixture<>(OFF);
        var setting = state.open();
        var first = new RoutedKeyboard(setting);
        var second = new RoutedKeyboard(setting);
        first.show(true, () -> true, () -> {});
        second.show(true, () -> true, () -> {});
        first.release();
        setting.recover();
        assertEquals(ON, state.current);
        second.release();
        assertEquals(List.of(ON, OFF), state.writes);
    }

    @Test public void lostAcknowledgementDoesNotRepeatAnAppliedRestore() throws Exception {
        var state = new SettingFixture<>(OFF);
        var keyboard = new RoutedKeyboard(state.open());
        keyboard.show(true, () -> true, () -> {});
        state.failAfterWrite = true;
        assertThrows(IOException.class, keyboard::release);
        assertNotNull(state.record);
        state.failAfterWrite = false;
        state.open().recover();
        assertNull(state.record);
        assertEquals(List.of(ON, OFF), state.writes);
    }

    @Test public void malformedReadDoesNotMeanAbsent() {
        assertThrows(IOException.class, () -> SystemSettingSwitch.Value.parse("permission denied"));
        assertThrows(IOException.class, () -> SystemSettingSwitch.Value.parse("null"));
    }

    @Test public void binderNullIsTheOnlyAbsentValue() throws Exception {
        assertEquals(ABSENT, SystemSettingSwitch.Value.parse(null));
        assertEquals(ON, SystemSettingSwitch.Value.parse("1"));
        assertEquals(OFF, SystemSettingSwitch.Value.parse("0"));
    }
}

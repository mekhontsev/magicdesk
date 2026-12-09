package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

public final class TaskbarSignalIconTest {
    @Test public void signalLevelsMapToFiveBarIconsAndClampOutOfRangeValues() {
        assertEquals(R.drawable.ic_signal_cellular_0, TaskbarStatusIndicators.signalIcon(-1));
        assertEquals(R.drawable.ic_signal_cellular_0, TaskbarStatusIndicators.signalIcon(0));
        assertEquals(R.drawable.ic_signal_cellular_1, TaskbarStatusIndicators.signalIcon(1));
        assertEquals(R.drawable.ic_signal_cellular_2, TaskbarStatusIndicators.signalIcon(2));
        assertEquals(R.drawable.ic_signal_cellular_3, TaskbarStatusIndicators.signalIcon(3));
        assertEquals(R.drawable.ic_signal_cellular_4, TaskbarStatusIndicators.signalIcon(4));
        assertEquals(R.drawable.ic_signal_cellular_4, TaskbarStatusIndicators.signalIcon(5));
    }

    @Test public void levelZeroIsWeakWhenACellIsMeasuredAndNoneOtherwise() {
        assertEquals(R.string.signal_status_none, TaskbarStatusIndicators.signalDescription(false, 0));
        assertEquals(R.string.signal_status_weak, TaskbarStatusIndicators.signalDescription(true, 0));
        assertEquals(R.string.signal_status_level, TaskbarStatusIndicators.signalDescription(true, 2));
    }

    @Test public void degradedIndicatorsReachTheirPanelButtonsMuted() throws Exception {
        // A panel button's style tints its symbol, so a muted symbol alone would show as any other.
        final String source = Files.readString(Path.of(RuntimeSourceFixture.MAIN + "TaskbarStatusIndicators.java"));
        assertTrue(source.contains("UiAppearance.componentContent(button, degraded ? UiColor.MUTED : null)"));
        assertTrue(source.contains("indicate(mNetworkButton, networkIcon(state.network()),"));
        assertTrue(source.contains("indicate(mSignalButton, signalIcon(state.signalLevel()), !state.signalMeasured())"));
    }
}

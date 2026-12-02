package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;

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
}

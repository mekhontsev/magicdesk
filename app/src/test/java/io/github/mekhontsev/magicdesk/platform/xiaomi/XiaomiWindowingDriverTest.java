package io.github.mekhontsev.magicdesk.platform.xiaomi;

import static org.junit.Assert.*;
import io.github.mekhontsev.magicdesk.PlatformComponent;
import io.github.mekhontsev.magicdesk.PlatformDevice;
import org.junit.Test;

public final class XiaomiWindowingDriverTest {
    public static final class Stack {
        public int stackId = 42;
        public float freeFormScale = .5687943f;
        public boolean isNormalFreeForm = true;
        public boolean inPinMode;
    }
    public static final class Task {
        public int taskId = 42;
        public Stack miuiFreeFormStackInfo = new Stack();
    }
    public static final class StaticInfo {
        public int taskId = 42;
        public static Stack miuiFreeFormStackInfo;
    }
    public static final class Token {}
    public static final class Change {
        float scale;
        public Change setMiuiFreeformScale(float value) { scale = value; return this; }
    }
    public static class Generic {
        public void setScale(Token token, float value) { fail("not the freeform scale"); }
    }
    public static final class Transaction extends Generic {
        final java.util.Map<Token,Change> changes = new java.util.HashMap<>();
        public Transaction setMiuiFreeformInfoChange(Token token, Change change) {
            changes.put(token, change);
            return this;
        }
    }

    private static XiaomiWindowingDriver driver() {
        return XiaomiWindowingDriver.inspect(Task.class, Transaction.class.getName(), Token.class.getName());
    }

    @Test public void requiresPairedApiNotDeviceIdentityOrGenericScale() {
        assertNull(XiaomiWindowingDriver.inspect(Task.class, Generic.class.getName(), Token.class.getName()));
        assertNull(XiaomiWindowingDriver.inspect(Object.class, Transaction.class.getName(), Token.class.getName()));
        assertNull(XiaomiWindowingDriver.inspect(StaticInfo.class, Transaction.class.getName(), Token.class.getName()));
        var adapter = driver();
        assertTrue(adapter.match(new PlatformDevice("", "", "", "", "", "", 36)).matched);
        assertEquals(java.util.Set.of(PlatformComponent.WINDOWING), adapter.components());
        assertTrue(adapter.hasScaledWindows() && adapter.prefersUnitScale());
        assertTrue(adapter.resetsModeOnReparent());
    }

    @Test public void onlyOwnNormalFloatingTasksHaveAUsableScale() {
        var adapter = driver();
        var task = new Task();
        var stack = task.miuiFreeFormStackInfo;
        assertEquals(.5687943f, adapter.taskScale(task), 0);
        stack.freeFormScale = .73475176f;
        assertEquals(.73475176f, adapter.taskScale(task), 0);
        stack.inPinMode = true;
        assertTrue(Float.isNaN(adapter.taskScale(task)));
        stack.inPinMode = false;
        stack.isNormalFreeForm = false;
        assertTrue(Float.isNaN(adapter.taskScale(task)));
        stack.isNormalFreeForm = true;
        stack.stackId++;
        assertTrue(Float.isNaN(adapter.taskScale(task)));
        stack.stackId = task.taskId = -1;
        assertTrue(Float.isNaN(adapter.taskScale(task)));
        stack.stackId = task.taskId = 42;
        stack.freeFormScale = Float.NaN;
        assertTrue(Float.isNaN(adapter.taskScale(task)));
        task.miuiFreeFormStackInfo = null;
        assertTrue(Float.isNaN(adapter.taskScale(task)));
    }

    @Test public void transactionCarriesOneIndependentChangePerToken() throws Exception {
        var adapter = driver();
        var tx = new Transaction();
        var first = new Token();
        var second = new Token();
        adapter.prepareTaskGeometry(tx, first, 1f);
        adapter.prepareTaskGeometry(tx, second, .73475176f);
        assertEquals(1f, tx.changes.get(first).scale, 0);
        assertEquals(.73475176f, tx.changes.get(second).scale, 0);
        assertThrows(IllegalArgumentException.class, () -> adapter.prepareTaskGeometry(tx, first, 0));
        assertEquals(1f, tx.changes.get(first).scale, 0);
        assertNull(adapter.taskScalePeer(42));
    }
}

package io.github.mekhontsev.magicdesk.platform.xiaomi;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import io.github.mekhontsev.magicdesk.TaskWindowGeometry;
import io.github.mekhontsev.magicdesk.WindowGeometryExtension;

/** Normal floating tasks only. Mini windows and pinned bubbles have separate geometry. */
public final class XiaomiWindowingDriver extends WindowGeometryExtension {
    private final Field stackInfo, taskId, stackId, scale, normal, pinned;
    private final Constructor<?> change;
    private final Method setScale, setChange;

    public static XiaomiWindowingDriver inspect(Class<?> task, String transaction, String token) {
        try {
            return new XiaomiWindowingDriver(task, transaction, token);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    private XiaomiWindowingDriver(Class<?> task, String transaction, String token)
            throws ReflectiveOperationException {
        stackInfo = task.getField("miuiFreeFormStackInfo");
        if (Modifier.isStatic(stackInfo.getModifiers())) throw new NoSuchFieldException(stackInfo.getName());
        Class<?> stack = stackInfo.getType();
        taskId = field(task, "taskId", int.class);
        stackId = field(stack, "stackId", int.class);
        scale = field(stack, "freeFormScale", float.class);
        normal = field(stack, "isNormalFreeForm", boolean.class);
        pinned = field(stack, "inPinMode", boolean.class);
        ClassLoader loader = task.getClassLoader();
        Class<?> wct = Class.forName(transaction, false, loader);
        Class<?> wc = Class.forName(token, false, loader);
        // Derive the paired change type from the public transaction signature.
        // The unrelated WCT.setScale method does not update freeform geometry.
        Method writer = null;
        for (Method method : wct.getMethods()) {
            if (!method.getName().equals("setMiuiFreeformInfoChange")) continue;
            Class<?>[] params = method.getParameterTypes();
            if (params.length == 2 && params[0] == wc && !Modifier.isStatic(method.getModifiers())) {
                if (writer != null) throw new NoSuchMethodException("ambiguous geometry writer");
                writer = method;
            }
        }
        if (writer == null) throw new NoSuchMethodException("missing geometry writer");
        setChange = writer;
        Class<?> info = writer.getParameterTypes()[1];
        change = info.getConstructor();
        setScale = info.getMethod("setMiuiFreeformScale", float.class);
        if (Modifier.isStatic(setScale.getModifiers())) throw new NoSuchMethodException("static writer");
    }

    private static Field field(Class<?> owner, String name, Class<?> type) throws NoSuchFieldException {
        Field field = owner.getField(name);
        if (field.getType() != type || Modifier.isStatic(field.getModifiers())) throw new NoSuchFieldException(name);
        return field;
    }

    @Override public String id() { return "xiaomi"; }
    @Override public String name() { return "Xiaomi window geometry"; }
    @Override protected boolean canReadTaskScale() { return true; }
    @Override public ScalePolicy scalePolicy() { return ScalePolicy.REFLOW; }
    @Override public boolean resetsModeOnReparent() { return true; }
    @Override public String geometryDiagnostic() { return "TaskInfo freeform scale; WCT freeform change"; }

    @Override public float taskScale(Object task) {
        if (task == null) return Float.NaN;
        try {
            Object stack = stackInfo.get(task);
            if (stack == null || !normal.getBoolean(stack) || pinned.getBoolean(stack)) return Float.NaN;
            int id = taskId.getInt(task);
            if (id < 0 || id != stackId.getInt(stack)) return Float.NaN;
            float value = scale.getFloat(stack);
            return TaskWindowGeometry.validScale(value) ? value : Float.NaN;
        } catch (ReflectiveOperationException | RuntimeException error) {
            return Float.NaN;
        }
    }

    @Override public void prepareTaskGeometry(Object transaction, Object token, float value)
            throws ReflectiveOperationException {
        if (!TaskWindowGeometry.validScale(value)) throw new IllegalArgumentException("invalid task scale");
        Object update = change.newInstance();
        setScale.invoke(update, value);
        setChange.invoke(transaction, token, update);
    }
}

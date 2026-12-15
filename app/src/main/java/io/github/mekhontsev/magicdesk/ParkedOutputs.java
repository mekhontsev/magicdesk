package io.github.mekhontsev.magicdesk;

import java.util.HashMap;
import java.util.Map;

/** Last successful output binding, not a saved layout. Only live owned displays can be resumed. */
final class ParkedOutputs {
    private final Map<String, DesktopDisplayInfo> sources = new HashMap<>();

    void presented(DesktopDisplayInfo source, DesktopDisplayInfo output) {
        boolean portable = source.owned && "virtual".equals(source.source);
        if (portable) sources.values().removeIf(previous -> previous.uniqueId.equals(source.uniqueId));
        if (!output.externalOutput()) return;
        String key = DisplayProfiles.key(output);
        if (portable) sources.put(key, source);
        else sources.remove(key);
    }

    void removed(int id) {
        sources.values().removeIf(source -> source.id == id);
    }

    DesktopDisplayInfo previous(DesktopDisplayInfo output) {
        return output.externalOutput() ? sources.get(DisplayProfiles.key(output)) : null;
    }
}

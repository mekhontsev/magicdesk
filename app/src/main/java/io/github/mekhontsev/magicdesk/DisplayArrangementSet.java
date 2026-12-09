package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Live displays seen through the shared catalog, keyed by their stable profile identity. */
final class DisplayArrangementSet {
    record Member(String key, int displayId, String label, int width, int height, int densityDpi) { }

    private final List<Member> mMembers;

    private DisplayArrangementSet(final List<Member> members) {
        mMembers = List.copyOf(members);
    }

    static DisplayArrangementSet of(final DesktopDisplayInfo[] displays) {
        final List<Member> members = new ArrayList<>();
        final java.util.Set<String> keys = new java.util.HashSet<>();
        for (final DesktopDisplayInfo display : displays) {
            if (display == null || display.width <= 0 || display.height <= 0) continue;
            final String key = DisplayProfiles.key(display);
            // Two live displays cannot share one arrangement slot.
            if (!keys.add(key)) continue;
            members.add(new Member(key, display.id, display.name, display.width, display.height,
                    display.densityDpi));
        }
        return new DisplayArrangementSet(members);
    }

    List<Member> members() {
        return mMembers;
    }

    DisplayArrangement resolve() {
        final List<DisplayArrangement.Size> sizes = new ArrayList<>();
        for (final Member member : mMembers) {
            sizes.add(new DisplayArrangement.Size(member.key(), member.width(), member.height()));
        }
        final List<String> keys = new ArrayList<>();
        for (final Member member : mMembers) keys.add(member.key());
        return DisplayArrangement.resolve(sizes, DisplayProfileStore.arrangement(keys));
    }

    Map<String, String> labels() {
        final Map<String, String> labels = new LinkedHashMap<>();
        for (final Member member : mMembers) labels.put(member.key(), member.label() + " [" + member.displayId() + "]");
        return labels;
    }

    Map<String, Integer> densities() {
        final Map<String, Integer> densities = new LinkedHashMap<>();
        for (final Member member : mMembers) densities.put(member.key(), member.densityDpi());
        return densities;
    }

    Member byDisplay(final int displayId) {
        for (final Member member : mMembers) if (member.displayId() == displayId) return member;
        return null;
    }

    Member byKey(final String key) {
        for (final Member member : mMembers) if (member.key().equals(key)) return member;
        return null;
    }
}

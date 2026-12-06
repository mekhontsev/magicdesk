package io.github.mekhontsev.magicdesk;

/** Matches Android's full or short flattened ComponentName without allocating in task observers. */
final class ComponentNames {
    private ComponentNames() {}

    static boolean matches(String flattened, String pkg, String cls) {
        int slash = pkg.length();
        if (flattened == null || cls == null || flattened.length() <= slash + 1
                || flattened.charAt(slash) != '/' || !flattened.startsWith(pkg)) return false;
        int offset = slash + 1;
        boolean relative = flattened.charAt(offset) == '.';
        int prefix = relative ? slash : 0;
        return (!relative || cls.startsWith(pkg))
                && cls.length() - prefix == flattened.length() - offset
                && flattened.regionMatches(offset, cls, prefix, flattened.length() - offset);
    }
}

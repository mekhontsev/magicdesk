package io.github.mekhontsev.magicdesk;

import java.util.List;
import org.json.JSONObject;

/** Saved source and execution identity, independent of packaging, command and display. */
record LauncherTarget(String source, String path, String termuxPackage, int termuxUid, int shellUid, long profile) {
    LauncherTarget {
        if ("native".equals(source)) {
            if (path==null || path.isBlank() || path.length()>80 || !path.equals(path.strip())
                    || path.chars().anyMatch(Character::isISOControl) || !"".equals(termuxPackage)
                    || termuxUid!=-1 || shellUid!=-1 || profile<0)
                throw new IllegalArgumentException("Invalid capsule name or identity");
        } else if (!List.of("termux", "guest", "desktop", "environment").contains(source) || path == null || !path.startsWith("/")
                || path.indexOf('\0') >= 0 || path.length() > 4096 || profile < 0
                || termuxPackage == null || (!termuxPackage.isEmpty() && !PackageNameValidator.isSafe(termuxPackage))
                || (termuxPackage.isEmpty() ? termuxUid != -1 : termuxUid < 0)
                || (source.equals("environment") && !termuxPackage.isEmpty())
                || (source.equals("termux") ? shellUid != -1 || termuxPackage.isEmpty()
                        : shellUid != 0 && shellUid != 2000 && !((source.equals("guest") || source.equals("environment")) && shellUid >= 10000
                                && shellUid % 100000 >= 10000 && shellUid % 100000 <= 19999)))
            throw new IllegalArgumentException("Invalid launcher source identity");
    }
    // A native capsule is named in a profile. It never refers to a host path or executor.
    static LauncherTarget nativeCapsule(String name, long profile) {
        return new LauncherTarget("native", name.strip(), "", -1, -1, profile);
    }
    CapsuleType capsuleType() {
        return switch (source) {
            case "environment" -> CapsuleType.LINUX;
            case "native" -> CapsuleType.NATIVE;
            default -> null;
        };
    }
    boolean capsule() { return capsuleType()!=null; }
    JSONObject json() throws org.json.JSONException {
        return new JSONObject().put("source", source).put("path", path).put("termuxPackage", termuxPackage)
                .put("termuxUid", termuxUid).put("shellUid", shellUid).put("profile", profile);
    }
    static LauncherTarget parse(JSONObject json) throws org.json.JSONException {
        return new LauncherTarget(json.getString("source"), json.getString("path"), json.getString("termuxPackage"),
                json.getInt("termuxUid"), json.getInt("shellUid"), json.getLong("profile"));
    }
}

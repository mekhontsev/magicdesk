package io.github.mekhontsev.magicdesk;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Execution identity shared by history, graphical reuse and unattended launch approval. */
final class ApplicationRecipeKey {
    private ApplicationRecipeKey() { }

    static String of(DesktopApplicationShortcut shortcut, String sourcePath, String termuxPackage) {
        if (shortcut.defaultLaunch) {
            AppReference reference = AppReference.forTarget(shortcut.application, shortcut.launchTarget);
            if (reference != null) return digest("android", reference.persistentKey());
        }
        String command = "";
        if (shortcut.hasExecLaunch()) command = shortcut.literalExec
                ? DesktopExecTemplate.expandArguments(shortcut.exec, DesktopLaunchArguments.empty(), shortcut.name, shortcut.icon, sourcePath)
                : DesktopExecTemplate.expand(shortcut.exec, DesktopLaunchArguments.empty(), shortcut.name, shortcut.icon, sourcePath);
        // Presentation and file location are not application identity. Field codes such as %k
        // still distinguish launches when their expansion actually changes the command.
        return digest(termuxPackage, shortcut.application == null ? "" : shortcut.application.persistentKey(),
                shortcut.launchTarget == null ? "" : shortcut.launchTarget.stableKey(),
                shortcut.intentUri, shortcut.appShortcutId, Boolean.toString(shortcut.defaultLaunch),
                shortcut.execBackend.wireName, command, Boolean.toString(shortcut.terminal),
                shortcut.workingDirectory, shortcut.graphics == null ? "" : shortcut.graphics.protocol().name(),
                shortcut.graphics == null ? "" : shortcut.graphics.desktop() ? "desktop" : "application",
                shortcut.graphics == null ? "" : shortcut.graphics.keyboardDirectory(),
                shortcut.graphics == null ? "" : shortcut.graphics.fileEnvironment(),
                shortcut.graphics == null ? "" : shortcut.graphics.connectionMode().wireName);
    }

    static String digest(String... values) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                digest.update((value.length() + ":").getBytes(StandardCharsets.UTF_8));
                digest.update(value.getBytes(StandardCharsets.UTF_8));
            }
            StringBuilder key = new StringBuilder();
            for (byte value : digest.digest()) key.append(Character.forDigit((value & 255) >>> 4, 16)).append(Character.forDigit(value & 15, 16));
            return key.toString();
        }
        catch (NoSuchAlgorithmException error) { throw new AssertionError(error); }
    }
}

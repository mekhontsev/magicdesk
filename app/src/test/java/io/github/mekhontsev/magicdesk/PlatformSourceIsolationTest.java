package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public final class PlatformSourceIsolationTest {
    private static final Path MAIN_JAVA = Path.of("src", "main", "java");
    private static final String PACKAGE = "io/github/mekhontsev/magicdesk/";
    private static final Layer PLATFORM = new Layer("platform", "PlatformDrivers");
    private static final Layer SOC = new Layer("soc", "SocDisplayModeBackends");
    private static final List<String> NUBIA_IDS = List.of(
            "\"cn.nubia", "\"com.zte", "\"com.redmagic", "\"redmagic.app.manager",
            "\"setSFOption", "\"RedMagicAppManager", "\"ColorfulLightService", "\"/sys/kernel/lcd_enhance/");
    private static final List<String> HONOR_IDS = List.of(
            "hnTaskInfoEx", "mFreeformScale", "getHnWindowContainerTransactionEx", "\"setFreeformScale\"");
    private static final List<String> SOC_IDS = List.of(
            "vendor.qti.hardware.display.config", "vendor.qti_display_config");
    private static final List<String> XIAOMI_IDS = List.of(
            "miuiFreeFormStackInfo", "setMiuiFreeformInfoChange", "setMiuiFreeformScale", "miui.app.");

    @Test public void productionSourcesRespectPlatformAndSocBoundaries() throws IOException {
        var violations = new ArrayList<String>();
        try (var paths = Files.walk(MAIN_JAVA)) {
            var sources = paths.filter(path -> path.toString().endsWith(".java")).iterator();
            while (sources.hasNext()) {
                Path source = sources.next();
                String path = MAIN_JAVA.relativize(source).toString().replace('\\', '/');
                String body = Files.readString(source);
                PLATFORM.check(path, body, violations);
                SOC.check(path, body, violations);
                if (!path.startsWith(PLATFORM.directory + "nubia/"))
                    reject(path, body, NUBIA_IDS, violations);
                if (!path.startsWith(PLATFORM.directory + "honor/"))
                    reject(path, body, HONOR_IDS, violations);
                if (!path.startsWith(PLATFORM.directory + "xiaomi/"))
                    reject(path, body, XIAOMI_IDS, violations);
                if (!path.startsWith(SOC.directory))
                    reject(path, body, SOC_IDS, violations);
                if (path.startsWith(PLATFORM.directory))
                    reject(path, body, List.of("DesktopRuntimeBridge"), violations);
                else if (!path.equals(PACKAGE + "PlatformDiagnostics.java")
                        && !path.equals(PACKAGE + "DesktopSelfTestInputSuite.java"))
                    reject(path, body, List.of("hasNativeCaptionSnapSelfTest("), violations);
            }
        }
        assertTrue(String.join("\n", violations), violations.isEmpty());
    }

    @Test public void aSameLayerReferenceDoesNotMaskAnotherVendorOnTheSameLine() {
        var violations = new ArrayList<String>();
        String caller = PLATFORM.directory + "honor/Test.java";
        String prefix = PLATFORM.directory.replace('/', '.');
        PLATFORM.check(caller, prefix + "honor.Allowed.use(" + prefix + "nubia.Foreign.value);", violations);
        assertEquals(List.of(caller + ": " + prefix + "nubia"), violations);
    }

    private static void reject(String path, String body, List<String> identifiers, List<String> violations) {
        for (String id : identifiers)
            if (body.contains(id)) violations.add(path + ": " + id);
    }

    private static final class Layer {
        final String directory;
        final String selector;
        final Pattern references;

        Layer(String name, String selector) {
            this.directory = PACKAGE + name + "/";
            this.selector = PACKAGE + selector + ".java";
            references = Pattern.compile("(?:" + Pattern.quote(directory.replace('/', '.')) + "|"
                    + Pattern.quote(directory) + ")([\\p{javaJavaIdentifierPart}]+)?");
        }

        void check(String path, String body, List<String> violations) {
            if (path.equals(selector)) return;
            int end = path.indexOf('/', directory.length());
            String owner = path.startsWith(directory) && end >= 0 ? path.substring(directory.length(), end) : null;
            var matches = references.matcher(body);
            while (matches.find()) {
                if (owner == null || !owner.equals(matches.group(1)))
                    violations.add(path + ": " + matches.group());
            }
        }
    }
}

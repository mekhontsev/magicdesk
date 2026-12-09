package io.github.mekhontsev.magicdesk;

import android.content.res.Configuration;
import java.util.HashMap;
import org.junit.Test;
import static org.junit.Assert.*;

public final class LinuxAppearanceTest {
    @Test public void systemPreferenceDoesNotDependOnDesktopOrShellPalette() {
        assertEquals(1, LinuxAppearance.resolve(Configuration.UI_MODE_TYPE_DESK | Configuration.UI_MODE_NIGHT_YES));
        assertEquals(2, LinuxAppearance.resolve(Configuration.UI_MODE_NIGHT_NO));
        assertEquals(0, LinuxAppearance.resolve(Configuration.UI_MODE_NIGHT_UNDEFINED));
    }

    @Test public void wholeDesktopHasNoSettingsOwnerOrClientWrapper() {
        var launch = new LinuxAppearanceLaunch("/lib", false, false, 1);
        var env = new HashMap<String, String>();
        launch.configure(env);
        assertTrue(env.isEmpty());
        LinuxAppearanceLaunch.useExecutorAdmission(env);
        assertTrue(env.isEmpty());
        assertEquals("", launch.exports());
        assertEquals("exec desktop", launch.command("exec desktop", "/bin/sh"));
    }

    @Test public void clientsUseAnIsolatedReadOnlySubscriptionAndPreserveCommandSyntax() {
        var launch = new LinuxAppearanceLaunch("/lib ' files", true, false, 2);
        var env = new HashMap<String, String>();
        launch.configure(env);
        assertEquals("2", env.get("MAGICDESK_COLOR_SCHEME"));
        assertTrue(env.get("MAGICDESK_APPEARANCE_TOKEN").matches("[0-9a-f]{64}"));
        String token = env.get("MAGICDESK_APPEARANCE_TOKEN");
        assertFalse(env.get("MAGICDESK_APPEARANCE_SOCKET").isEmpty());
        LinuxAppearanceLaunch.useExecutorAdmission(env);
        assertEquals("", env.get("MAGICDESK_APPEARANCE_SOCKET"));
        assertEquals(token, env.get("MAGICDESK_APPEARANCE_TOKEN"));
        String command = "printf '%s' \"$HOME\"; exec app --arg='value'";
        assertEquals("exec " + ShellCommandLine.quote("/lib ' files/libmagicdesk_linux_settings.so")
                + " -- '/bin/sh' -c " + ShellCommandLine.quote(command), launch.command(command, "/bin/sh"));
        assertFalse(launch.exports().contains("GTK_THEME"));
        var guest = new LinuxAppearanceLaunch("/lib", true, true, 1);
        assertEquals(command, guest.command(command, "/bin/sh"));
        assertFalse(guest.exports().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new LinuxAppearanceLaunch("/lib", true, false, 3));
    }

    @Test public void lifecycleUsesConfigurationEventsAndReleasesTheSubscription() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                interface IntConsumer extends java.util.function.IntConsumer {}
                interface ComponentCallbacks {
                    void onConfigurationChanged(Configuration value);
                    void onLowMemory();
                }
                static final class Configuration {
                    static final int UI_MODE_NIGHT_MASK=48, UI_MODE_NIGHT_YES=32, UI_MODE_NIGHT_NO=16;
                    int uiMode=UI_MODE_NIGHT_NO;
                }
                static final class HostedColorScheme { static final int NONE=0,DARK=1,LIGHT=2; }
                static class android { static class util { static class Log {
                    static void w(String t,String m,Throwable error) {}
                } } }
                static final class Context {
                    final Configuration config=new Configuration();
                    ComponentCallbacks callback;
                    int starts,stops;
                    Context getApplicationContext(){return this;}
                    Context getResources(){return this;}
                    Configuration getConfiguration(){return config;}
                    void registerComponentCallbacks(ComponentCallbacks cb) {
                        check(callback==null, "duplicate subscription"); starts++; callback=cb;
                    }
                    void unregisterComponentCallbacks(ComponentCallbacks cb) {
                        check(callback==cb, "removed another subscription"); callback=null; stops++;
                    }
                }
                """ + "static " + RuntimeSourceFixture.nestedClass("LinuxAppearance", "LinuxAppearance") + """
                public static void verify() {
                    Context ctx=new Context();
                    var owner=new OperationResources();
                    LinuxAppearance.follow(ctx,owner,scheme -> { throw new IllegalStateException("initial notification"); });
                    check(ctx.callback==null && ctx.stops==1, "failed initial delivery leaked subscription");
                    List<Integer> values=new ArrayList<>();
                    boolean[] fail={false};
                    LinuxAppearance.follow(ctx,owner,scheme -> {
                        if(fail[0]) throw new IllegalStateException("renderer unavailable");
                        values.add(scheme);
                    });
                    var saved=ctx.callback;
                    saved.onConfigurationChanged(ctx.config);
                    check(values.equals(List.of(2)), "duplicated initial notification");
                    ctx.config.uiMode=Configuration.UI_MODE_NIGHT_YES;
                    fail[0]=true; saved.onConfigurationChanged(ctx.config);
                    fail[0]=false; saved.onConfigurationChanged(ctx.config);
                    check(values.equals(List.of(2,1)), "failure marked theme delivered");
                    owner.close(); owner.close();
                    ctx.config.uiMode=Configuration.UI_MODE_NIGHT_NO;
                    saved.onConfigurationChanged(ctx.config);
                    LinuxAppearance.follow(ctx,owner,values::add);
                    check(ctx.starts==2 && ctx.stops==2 && values.equals(List.of(2,1)), "retired subscription revived");
                    var closing=new OperationResources();
                    LinuxAppearance.follow(ctx,closing,scheme -> closing.close());
                    check(ctx.starts==3 && ctx.stops==3 && ctx.callback==null,"owner closed during handoff");
                }
                """, "OperationResources", "ResourceCleanup");
    }
}

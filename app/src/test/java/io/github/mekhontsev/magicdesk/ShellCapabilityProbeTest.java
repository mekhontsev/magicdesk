package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class ShellCapabilityProbeTest {
    @Test public void permissionsAndApisAreIndependentAndProbingNeverSendsInput() throws Exception {
        String owner = "ShellCapabilityProbe";
        RuntimeSourceFixture.verify("""
                static final String[] PERMISSIONS = {"android.permission.INJECT_EVENTS",
                        "android.permission.SET_KEYBOARD_LAYOUT", "android.permission.OTHER"};
                static class Process { static int myUid(){return 2000;} static int myPid(){return 123;} }
                static class PackageManager { static final int PERMISSION_GRANTED=0; }
                static class Context {
                    int reads; boolean denied;
                    int checkPermission(String name, int pid, int uid){
                        check(pid==123 && uid==2000, "wrong identity");
                        reads++; return denied ? -1 : 0;
                    }
                }
                static int injections, writers;
                static class FrameworkInputInjectionApi {
                    FrameworkInputInjectionApi(){injections++; throw new NoClassDefFoundError();}
                }
                static class FrameworkKeyboardLayoutApi {void requireWriteApi(){writers++;}}
                static String usefulMessage(Throwable error){return error.toString();}
                public static void verify(){
                    var context = new Context(); var out = new StringBuilder();
                    appendPermissions(out, context);
                    check(out.toString().contains("input.inject=unavailable") &&
                            out.toString().contains("input.layout_write=granted") &&
                            out.toString().contains("permission.other=granted"), "lost independent results");
                    context.denied=true; out.setLength(0); appendPermissions(out,context);
                    check(out.toString().contains("input.inject=denied") && context.reads==6,
                            "unnecessary permission lookup or false grant");
                    out.setLength(0); appendPermissions(out,null);
                    check(out.toString().contains("input.layout_write=unknown") &&
                            injections==1 && writers==1, "resolved API without a known grant");
                }
                """ + RuntimeSourceFixture.nestedClass(owner, "InputApi")
                + RuntimeSourceFixture.topLevelMethods(owner, "appendPermissions", "appendInputApi", "append", "clean"));
    }
}

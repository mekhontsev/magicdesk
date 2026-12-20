package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class McpCredentialSettingsTest {
    @Test public void readsDoNotProvisionAndExplicitSetupKeepsTransportTokensSeparate() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Context {
                    static final int MODE_PRIVATE=0;
                    SharedPreferences prefs=new SharedPreferences();
                    Context getApplicationContext(){return this;}
                    SharedPreferences getSharedPreferences(String key,int mode){return prefs;}
                }
                static class SharedPreferences {
                    Map<String,Object> data = new HashMap<>();
                    int writes, grants;
                    boolean getBoolean(String k, boolean fallback) { return (boolean)data.getOrDefault(k, fallback); }
                    int getInt(String k, int fallback) { return (int)data.getOrDefault(k, fallback); }
                    String getString(String k, String fallback) { return (String)data.getOrDefault(k, fallback); }
                    Set<String> getStringSet(String k, Set<String> fallback) { grants++; return (Set<String>)data.getOrDefault(k,fallback); }
                    Editor edit() { return new Editor(); }
                    class Editor {
                        Map<String,Object> values = new HashMap<>();
                        Editor putString(String k, String v) { values.put(k,v); return this; }
                        Editor putInt(String k, int v) { values.put(k,v); return this; }
                        Editor putStringSet(String k, Set<String> v) { values.put(k,v); return this; }
                        Editor putBoolean(String k, boolean v) { values.put(k,v); return this; }
                        Editor remove(String k) { values.put(k,null); return this; }
                        boolean commit() { writes++; values.forEach((k,v) -> { if (v==null) data.remove(k); else data.put(k,v); }); return true; }
                    }
                }
                record McpAccessPolicy(Set<String> names) {}
                static class SecureRandom extends java.security.SecureRandom {}
                """
                + "static " + RuntimeSourceFixture.nestedClass("MagicDeskMcpPreferences", "MagicDeskMcpPreferences")
                + """
                public static void verify() {
                    var c = new Context();
                    var prefs = c.prefs;
                    var initial = MagicDeskMcpPreferences.load(c);
                    check(initial.token.isEmpty() && prefs.writes == 0, "passive read created credentials");
                    int grants = prefs.grants;
                    check(MagicDeskMcpPreferences.activeToken(c,false).isEmpty(), "disabled endpoint");
                    String local = MagicDeskMcpPreferences.localConnectionToken(c);
                    check(!local.isEmpty() && local.equals(MagicDeskMcpPreferences.localConnectionToken(c))
                            && prefs.writes == 1, "copy did not reuse the provisioned credential");
                    check(MagicDeskMcpPreferences.setEnabled(c,true), "enable failed");
                    check(MagicDeskMcpPreferences.activeToken(c,false).equals(local), "enable rotated token");
                    check(MagicDeskMcpPreferences.configureNetwork(c,"wifi",8766)
                            && MagicDeskMcpPreferences.setNetworkEnabled(c,true), "network setup");
                    String remote = MagicDeskMcpPreferences.activeToken(c,true);
                    check(!remote.isEmpty() && !remote.equals(local), "transports share credentials");
                    MagicDeskMcpPreferences.regenerateToken(c);
                    check(!local.equals(MagicDeskMcpPreferences.activeToken(c,false))
                            && remote.equals(MagicDeskMcpPreferences.activeToken(c,true)), "rotation scope");
                    MagicDeskMcpPreferences.setNetworkEnabled(c,false);
                    check(MagicDeskMcpPreferences.activeToken(c,true).isEmpty(), "disabled network accepted");
                    check(prefs.grants == grants, "auth rebuilt access policies");
                    MagicDeskMcpPreferences.access(c,MagicDeskMcpPreferences.Scope.LOCAL);
                    check(prefs.grants == grants+1, "loaded unrelated transport permissions");
                    var scope = MagicDeskMcpPreferences.Scope.REMOTE;
                    check(MagicDeskMcpPreferences.pairRemote(c,"first"), "pair");
                    check(MagicDeskMcpPreferences.setAccess(c, scope, Set.of("control")), "remote permissions");
                    check(MagicDeskMcpPreferences.access(c, scope).names().contains("control") &&
                            MagicDeskMcpPreferences.access(c, MagicDeskMcpPreferences.Scope.LOCAL).names().isEmpty(),
                            "remote grant crossed scope");
                    check(MagicDeskMcpPreferences.remoteActive(c,"first"), "not active");
                    check(MagicDeskMcpPreferences.pairRemote(c,"second")
                            && !MagicDeskMcpPreferences.remoteActive(c,"first")
                            && MagicDeskMcpPreferences.access(c, scope).names().isEmpty(), "pair inherited authority");
                    check(MagicDeskMcpPreferences.setEnabled(c,false) && MagicDeskMcpPreferences.setEnabled(c,true)
                            && !MagicDeskMcpPreferences.remoteActive(c,"second"), "remote resumed after disable");
                    check(MagicDeskMcpPreferences.unpairRemote(c)
                            && !MagicDeskMcpPreferences.setRemoteEnabled(c,true), "forgotten client returned");
                    var fresh = new Context();
                    MagicDeskMcpPreferences.setEnabled(fresh,true);
                    check(fresh.prefs.writes==1 && !MagicDeskMcpPreferences.activeToken(fresh,false).isEmpty(),
                            "first enable did not atomically persist its token");
                }
                """);
    }
}

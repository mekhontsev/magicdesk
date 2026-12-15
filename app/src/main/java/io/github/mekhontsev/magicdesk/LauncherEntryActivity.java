package io.github.mekhontsev.magicdesk;

/** Only an installed, signed launcher can enter here. Its Intent carries no authority. */
public final class LauncherEntryActivity extends LauncherRequestActivity {
    @Override LauncherEntries.Lookup lookup() {
        String caller = getCallingPackage();
        return () -> LauncherExports.authenticate(this, caller).target();
    }
}

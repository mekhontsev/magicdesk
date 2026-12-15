package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.os.Bundle;

/** The launcher chooses the output by placing this Activity, never via an Intent extra. */
abstract class LauncherRequestActivity extends Activity {
    abstract LauncherEntries.Lookup lookup();

    @Override protected final void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null || getDisplay() == null) { finish(); return; }
        LauncherEntries.open(this, lookup(), getDisplay().getDisplayId(), null,
                () -> !isFinishing() && !isDestroyed(), this::complete);
    }

    private void complete(Throwable error) {
        if (error == null) { setResult(RESULT_OK); finish(); return; }
        CompatibilityDiagnostics.record("LAUNCHER-OPEN-001", "Could not launch saved application", "", error);
        UiDialogs.builder(this).setTitle(R.string.section_apps)
                .setMessage(getString(R.string.launcher_export_failed, ShellAccess.usefulMessage(error)))
                .setPositiveButton(android.R.string.ok, null).setOnDismissListener(dialog -> finish()).show();
    }
}

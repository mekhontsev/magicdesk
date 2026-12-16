package io.github.mekhontsev.magicdesk;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.widget.Toolbar;
import io.github.mekhontsev.magicdesk.AndroidStorageEnvironment.Access;
import io.github.mekhontsev.magicdesk.documents.AndroidFoldersActivity;

public final class GuestFolders extends AndroidFoldersActivity {
    static void show(Context context, GuestEnvironmentCatalog.Entry entry) {
        context.startActivity(new Intent(context,GuestFolders.class).putExtra(SCOPE,GuestLaunchSettings.scope(context,entry))
                .putExtra(LABEL,entry.label(context)));
    }
    @Override protected void configureToolbar(Toolbar toolbar, String scope) {
        toolbar.getMenu().add(R.string.phone_storage).setOnMenuItemClickListener(item -> {
            work(() -> new GuestLaunchSettings(getApplicationContext(), scope).phoneStorage(),
                    current -> chooseAccess(scope, current));
            return true;
        });
    }

    private void chooseAccess(String scope, Access current) {
        String[] options = {getString(R.string.hardware_off),
                getString(io.github.mekhontsev.magicdesk.connections.R.string.folder_ro),
                getString(io.github.mekhontsev.magicdesk.connections.R.string.folder_rw)};
        new AlertDialog.Builder(this).setTitle(R.string.phone_storage_scope)
                .setSingleChoiceItems(options, current.ordinal(), null)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    int index = ((AlertDialog) dialog).getListView().getCheckedItemPosition();
                    Access selection = Access.values()[index];
                    if (selection != Access.OFF && scope.startsWith("app:")
                            && !AndroidStorageEnvironment.accessible(android.os.Process.myUid())) {
                        requestAccess();
                        return;
                    }
                    work(() -> {
                        new GuestLaunchSettings(getApplicationContext(), scope).phoneStorage(selection);
                        return options[index];
                    }, mode -> android.widget.Toast.makeText(this, getString(
                            io.github.mekhontsev.magicdesk.connections.R.string.folder_next, mode),
                            android.widget.Toast.LENGTH_LONG).show());
                }).show();
    }

    private void requestAccess() {
        new AlertDialog.Builder(this).setTitle(R.string.phone_storage)
                .setMessage(R.string.phone_storage_permission)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.fromParts("package", getPackageName(), null)));
                    } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                        android.widget.Toast.makeText(this, ShellAccess.usefulMessage(unavailable),
                                android.widget.Toast.LENGTH_LONG).show();
                    }
                }).show();
    }

    @Override protected void changed(String scope) throws Exception {
        GuestFolderPublication.publish(getApplicationContext(),scope,true);
    }
}

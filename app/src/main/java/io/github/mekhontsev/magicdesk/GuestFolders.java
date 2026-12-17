package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.Intent;
import io.github.mekhontsev.magicdesk.documents.AndroidFoldersActivity;
import io.github.mekhontsev.magicdesk.documents.PhoneStorage;

public final class GuestFolders extends AndroidFoldersActivity {
    static void show(Context context, GuestEnvironmentCatalog.Entry entry) {
        context.startActivity(new Intent(context,GuestFolders.class).putExtra(SCOPE,GuestLaunchSettings.scope(context,entry))
                .putExtra(LABEL,entry.label(context)));
    }
    @Override protected PhoneStorage.Settings storageSettings(String scope) throws java.io.IOException {
        return new GuestLaunchSettings(getApplicationContext(),scope);
    }
    @Override protected void changed(String scope) throws Exception {
        GuestFolderPublication.publish(getApplicationContext(),scope,true);
    }
}

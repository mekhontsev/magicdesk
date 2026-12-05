package io.github.mekhontsev.magicdesk;

import android.content.Context;

import java.io.File;

/** Emulated shared storage as seen by the client profile, including from its shell service. */
final class ProfileSharedStorage {
    final File root;
    final String desktop;
    final String downloads;

    private ProfileSharedStorage(File root) {
        this.root = root;
        desktop = new File(root, "Desktop").getPath();
        downloads = new File(root, "Download").getPath();
    }

    // Only app-side UI/operations use the process identity. Privileged owners take their client's context.
    private static final class App {
        static final ProfileSharedStorage STORAGE = forProfile(FrameworkUserApi.userId(android.os.Process.myUserHandle()));
    }

    static ProfileSharedStorage app() { return App.STORAGE; }

    static ProfileSharedStorage forClient(Context client) {
        return forProfile(FrameworkUserApi.clientUserId(client));
    }

    static ProfileSharedStorage forProfile(int profileId) {
        if (profileId < 0) throw new IllegalArgumentException("missing storage profile");
        return new ProfileSharedStorage(new File("/storage/emulated", Integer.toString(profileId)));
    }
}

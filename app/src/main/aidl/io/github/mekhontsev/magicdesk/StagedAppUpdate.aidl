package io.github.mekhontsev.magicdesk;

parcelable StagedAppUpdate {
    int sessionId = -1;
    long versionCode;
    @nullable String versionName;
}

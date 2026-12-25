package io.github.mekhontsev.magicdesk.guestapp;

import android.content.Context;
import io.github.mekhontsev.magicdesk.CapsuleType;

/** The signed type is fixed. Only a Native terminal has a choice of launch mode. */
enum CapsuleProfile {
    LINUX(CapsuleType.LINUX,"Linux"), NATIVE(CapsuleType.NATIVE,"Native"), FULL(CapsuleType.NATIVE,"Native Full");

    final CapsuleType type;
    final String label;
    CapsuleProfile(CapsuleType type,String label) { this.type=type; this.label=label; }

    boolean canStart(CapsuleType owner,boolean installed,CapsuleConnection connection) {
        return type==owner && (this==LINUX ? installed && connection.canStart() : connection==CapsuleConnection.NONE);
    }

    static CapsuleProfile read(Context context,CapsuleType type) {
        if (type==CapsuleType.LINUX) return LINUX;
        return context.getSharedPreferences("launch",Context.MODE_PRIVATE).getBoolean("full",false) ? FULL : NATIVE;
    }

    void saveNative(Context context) {
        if (type!=CapsuleType.NATIVE) throw new IllegalStateException();
        context.getSharedPreferences("launch",Context.MODE_PRIVATE).edit().putBoolean("full",this==FULL).apply();
    }
}

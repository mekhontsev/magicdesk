package io.github.mekhontsev.magicdesk.documents;

import java.util.UUID;
import io.github.mekhontsev.magicdesk.GuestSessionOptions;
import org.json.JSONException;
import org.json.JSONObject;

/** One explicit export. Revocation retires the UUID even when the path is published again. */
record LinuxShare(String id, String scope, String label, String directory, String user, boolean writable, long inode) {
    LinuxShare {
        user = GuestSessionOptions.account(user);
        if (!UUID.fromString(id).toString().equals(id) || scope.isEmpty() || label.isBlank())
            throw new IllegalArgumentException("Invalid Linux folder or user");
        if (!directory.equals("~")) {
            if (!(directory.startsWith("/") || directory.startsWith("~/")))
                throw new IllegalArgumentException("Expected /path, ~ or ~/path");
            for (String part : directory.substring(directory.indexOf('/') + 1).split("/", -1))
                LinuxDocumentId.requireName(part);
        }
    }

    LinuxShare verified(long rootInode) {
        if (rootInode == 0) throw new IllegalArgumentException("Invalid folder identity");
        return new LinuxShare(id, scope, label, directory, user, writable, rootInode);
    }

    String name() {
        return directory.equals("~") ? label : directory.substring(directory.lastIndexOf('/') + 1);
    }

    String encode() throws JSONException {
        return new JSONObject().put("scope", scope).put("label", label).put("directory", directory)
                .put("user", user).put("writable", writable).put("inode", Long.toHexString(inode)).toString();
    }

    static LinuxShare decode(String id, String value) throws JSONException {
        var row = new JSONObject(value);
        return new LinuxShare(id, row.getString("scope"), row.getString("label"), row.getString("directory"),
                row.getString("user"), row.getBoolean("writable"), Long.parseUnsignedLong(row.getString("inode"), 16));
    }
}

package io.github.mekhontsev.magicdesk.documents;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** A grant belongs to one publication, not to an executor name or a reusable guest path.
 * Each child is identified by its directory entry and observed inode within that tree. */
record LinuxDocumentId(String root, String path) {
    LinuxDocumentId {
        if (!UUID.fromString(root).toString().equals(root)) throw new IllegalArgumentException("Invalid document root");
        if (!path.equals(".")) {
            if (path.getBytes(StandardCharsets.UTF_8).length > 4096) throw new IllegalArgumentException("Document path too long");
            for (String part : path.split("/", -1)) {
                int i = part.indexOf(':');
                if (i <= 0 || !Long.toHexString(Long.parseUnsignedLong(part.substring(0, i), 16)).equals(part.substring(0, i)))
                    throw new IllegalArgumentException("Invalid document identity");
                requireName(part.substring(i + 1));
            }
        }
    }

    static LinuxDocumentId parse(String id) {
        int slash = id.indexOf('/');
        if (slash < 0) return new LinuxDocumentId(id, ".");
        if (id.endsWith("/.")) throw new IllegalArgumentException("Invalid document path");
        return new LinuxDocumentId(id.substring(0, slash), id.substring(slash + 1));
    }

    static void requireName(String name) {
        if (!DocumentTree.validName(name) || !StandardCharsets.UTF_8.newEncoder().canEncode(name))
            throw new IllegalArgumentException("Invalid document name");
    }

    boolean isRoot() { return path.equals("."); }
    String name() { return path.substring(path.indexOf(':', path.lastIndexOf('/') + 1) + 1); }

    LinuxDocumentId parent() {
        if (isRoot()) throw new IllegalArgumentException("Cannot modify a shared root");
        int i = path.lastIndexOf('/');
        return new LinuxDocumentId(root, i < 0 ? "." : path.substring(0, i));
    }

    LinuxDocumentId child(String name, long inode) {
        requireName(name);
        return new LinuxDocumentId(root, (isRoot() ? "" : path + "/") + Long.toHexString(inode) + ":" + name);
    }

    boolean contains(LinuxDocumentId other) {
        return root.equals(other.root) && (isRoot() || path.equals(other.path) || other.path.startsWith(path + "/"));
    }

    @Override public String toString() { return isRoot() ? root : root + "/" + path; }
}

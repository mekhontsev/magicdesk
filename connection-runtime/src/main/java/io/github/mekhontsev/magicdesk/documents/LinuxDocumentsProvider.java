package io.github.mekhontsev.magicdesk.documents;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.json.JSONException;

/** SAF facade shared by the console executors and the independent environment APK. */
public abstract class LinuxDocumentsProvider extends DocumentsProvider {
    public static final String SUFFIX = ".linux.documents";
    private static final String[] ROOTS = {Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY, Root.COLUMN_FLAGS, Root.COLUMN_ICON};
    private static final String[] FILES = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS};
    private final HashMap<String, LinuxShareSession> sessions = new HashMap<>();
    private SharedPreferences saved;
    private String authority;

    protected abstract LinuxFileExecutor executor(String scope) throws IOException;
    protected boolean available(String scope) { return true; }

    @Override public final boolean onCreate() {
        var context = getContext();
        authority = context.getPackageName() + SUFFIX;
        saved = context.getSharedPreferences("linux-publications", Context.MODE_PRIVATE);
        return true;
    }

    // Only the owning APK's non-exported folder UI can change the set of publications.
    static LinuxDocumentsProvider local(Context context) {
        try (var client = context.getContentResolver().acquireContentProviderClient(context.getPackageName() + SUFFIX)) {
            if (client != null && client.getLocalContentProvider() instanceof LinuxDocumentsProvider local) return local;
            throw new IllegalStateException("Local Linux files provider is unavailable");
        }
    }

    private LinuxShare find(String id) {
        var value = saved.getString(id, null);
        if (value == null) return null;
        try { return LinuxShare.decode(id, value); }
        catch (JSONException | IllegalArgumentException ignored) { return null; }
    }

    List<LinuxShare> shares(String scope) {
        return saved.getAll().keySet().stream().map(this::find)
                .filter(row -> row != null && (scope == null || scope.equals(row.scope())))
                .sorted(java.util.Comparator.comparing(LinuxShare::directory)).toList();
    }

    boolean owns(String scope, Uri tree) {
        if (!authority.equals(tree.getAuthority())) return false;
        var share = find(LinuxDocumentId.parse(DocumentsContract.getTreeDocumentId(tree)).root());
        return share != null && share.scope().equals(scope);
    }

    LinuxShare publish(String scope, String label, String directory, String user, boolean writable,
                       CancellationSignal signal) throws IOException {
        var candidate = new LinuxShare(UUID.randomUUID().toString(), scope, label, directory, user, writable, 0);
        LinuxShare share;
        try (var probe = new LinuxShareSession(candidate)) {
            share = probe.use(this::executor, signal, tree -> candidate.verified(tree.root.inode()));
        }
        synchronized (sessions) {
            if (signal != null) signal.throwIfCanceled();
            for (var existing : shares(scope)) if (existing.inode() == share.inode() && existing.user().equals(user))
                throw new IOException("Folder already shared");
            try {
                if (!saved.edit().putString(share.id(), share.encode()).commit())
                    throw new IOException("Cannot save folder");
            } catch (JSONException e) { throw new IOException(e); }
        }
        notifyRoots();
        return share;
    }

    void unpublish(LinuxShare share) throws IOException {
        LinuxShareSession active;
        boolean committed;
        synchronized (sessions) {
            if (!share.equals(find(share.id()))) return;
            committed = saved.edit().remove(share.id()).commit();
            active = sessions.remove(share.id());
        }
        if (active != null) active.close();
        revokeDocumentPermission(share.id());
        notifyRoots();
        if (!committed) throw new IOException("Could not save revocation");
    }

    private void notifyRoots() {
        getContext().getContentResolver().notifyChange(DocumentsContract.buildRootsUri(authority), null);
    }

    /** A transport change can hide roots but must never transfer or erase the user's grants. */
    public static void refreshExecutors(Context context) {
        LinuxDocumentsProvider provider = local(context);
        if (provider.saved.getAll().isEmpty()) return;
        var retired = new java.util.ArrayList<LinuxShareSession>();
        synchronized (provider.sessions) {
            provider.sessions.entrySet().removeIf(entry -> {
                if (provider.available(entry.getValue().share.scope())) return false;
                retired.add(entry.getValue());
                return true;
            });
        }
        provider.notifyRoots();
        retired.forEach(LinuxShareSession::close);
    }

    private Uri children(LinuxDocumentId parent) {
        return DocumentsContract.buildChildDocumentsUri(authority, parent.toString());
    }

    private void changed(LinuxDocumentId parent) {
        getContext().getContentResolver().notifyChange(children(parent), null);
    }

    private interface Request<T> { T run(LinuxTree tree, LinuxShare share) throws IOException; }

    private <T> T use(LinuxDocumentId id, boolean write, CancellationSignal cancellation, Request<T> request)
            throws FileNotFoundException {
        long caller = Binder.clearCallingIdentity();
        try {
            LinuxShareSession session;
            synchronized (sessions) {
                session = sessions.computeIfAbsent(id.root(), key -> {
                    var share = find(key);
                    return share == null ? null : new LinuxShareSession(share);
                });
            }
            if (session == null) throw new FileNotFoundException("Folder not published");
            if (!available(session.share.scope())) throw new FileNotFoundException("Linux executor unavailable");
            if (write && !session.share.writable()) throw new FileNotFoundException("Read-only Linux folder");
            return session.use(this::executor, cancellation, tree -> request.run(tree, session.share));
        } catch (FileNotFoundException e) { throw e; }
        catch (IOException | IllegalStateException e) {
            var failure = new FileNotFoundException("Cannot access Linux folder: " + e.getMessage());
            failure.initCause(e);
            throw failure;
        } finally { Binder.restoreCallingIdentity(caller); }
    }

    @Override public final Cursor queryRoots(String[] projection) {
        var result = new MatrixCursor(projection == null ? ROOTS : projection);
        for (var row : shares(null)) {
            if (!available(row.scope())) continue;
            int flags = Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_IS_CHILD;
            if (row.writable()) flags |= Root.FLAG_SUPPORTS_CREATE;
            result.newRow().add(Root.COLUMN_ROOT_ID, row.id()).add(Root.COLUMN_DOCUMENT_ID, row.id())
                    .add(Root.COLUMN_TITLE, row.label()).add(Root.COLUMN_FLAGS, flags)
                    .add(Root.COLUMN_ICON, getContext().getApplicationInfo().icon)
                    .add(Root.COLUMN_SUMMARY, (row.user().isEmpty() ? "" : row.user() + ": ") + row.directory());
        }
        return result;
    }

    @Override public final boolean isChildDocument(String parent, String document) {
        try {
            var root = LinuxDocumentId.parse(parent);
            return root.contains(LinuxDocumentId.parse(document)) && saved.contains(root.root());
        } catch (IllegalArgumentException e) { return false; }
    }

    private static String mime(String name) {
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(Locale.ROOT));
            if (type != null) return type;
        }
        return "application/octet-stream";
    }

    private static void add(MatrixCursor result, LinuxShare share, LinuxDocumentId id, LinuxTree.Entry entry) {
        String name = id.isRoot() ? share.name() : id.name();
        int flags = 0;
        if (share.writable()) {
            flags = entry.directory() ? Document.FLAG_DIR_SUPPORTS_CREATE : Document.FLAG_SUPPORTS_WRITE;
            if (!id.isRoot()) flags |= Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME | Document.FLAG_SUPPORTS_MOVE;
        }
        result.newRow().add(Document.COLUMN_DOCUMENT_ID, id.toString()).add(Document.COLUMN_DISPLAY_NAME, name)
                .add(Document.COLUMN_MIME_TYPE, entry.directory() ? Document.MIME_TYPE_DIR : mime(name))
                .add(Document.COLUMN_SIZE, entry.directory() ? null : entry.size())
                .add(Document.COLUMN_LAST_MODIFIED, entry.modified()).add(Document.COLUMN_FLAGS, flags);
    }

    @Override public final Cursor queryDocument(String document, String[] projection) throws FileNotFoundException {
        var id = LinuxDocumentId.parse(document);
        return use(id, false, null, (tree, share) -> {
            var result = new MatrixCursor(projection == null ? FILES : projection, 1);
            add(result, share, id, tree.metadata(LinuxTree.STAT, id, null));
            return result;
        });
    }

    @Override public final Cursor queryChildDocuments(String document, String[] projection, String sortOrder)
            throws FileNotFoundException {
        var parent = LinuxDocumentId.parse(document);
        return use(parent, false, null, (tree, share) -> {
            var result = new MatrixCursor(projection == null ? FILES : projection);
            tree.list(parent, (name, entry) -> add(result, share, parent.child(name, entry.inode()), entry));
            result.setNotificationUri(getContext().getContentResolver(), children(parent));
            return result;
        });
    }

    @Override public final ParcelFileDescriptor openDocument(String document, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        var id = LinuxDocumentId.parse(document);
        int operation = LinuxTree.openMode(mode);
        return use(id, operation != LinuxTree.READ, signal, (tree, share) -> tree.open(id, operation));
    }

    @Override public final String createDocument(String document, String type, String name) throws FileNotFoundException {
        var parent = LinuxDocumentId.parse(document);
        LinuxDocumentId.requireName(name);
        int operation = Document.MIME_TYPE_DIR.equals(type) ? LinuxTree.MKDIR : LinuxTree.CREATE;
        var created = use(parent, true, null, (tree, share) -> tree.metadata(operation, parent, name));
        changed(parent);
        return parent.child(name, created.inode()).toString();
    }

    @Override public final void deleteDocument(String document) throws FileNotFoundException {
        var id = LinuxDocumentId.parse(document);
        var parent = id.parent();
        use(id, true, null, (tree, share) -> tree.metadata(LinuxTree.DELETE, id, null));
        changed(parent);
    }

    @Override public final String renameDocument(String document, String name) throws FileNotFoundException {
        var id = LinuxDocumentId.parse(document);
        var parent = id.parent();
        LinuxDocumentId.requireName(name);
        var renamed = use(id, true, null, (tree, share) -> tree.metadata(LinuxTree.RENAME, id, name));
        changed(parent);
        return parent.child(name, renamed.inode()).toString();
    }

    @Override public final String moveDocument(String document, String from, String to) throws FileNotFoundException {
        var id = LinuxDocumentId.parse(document);
        var parent = id.parent();
        var target = LinuxDocumentId.parse(to);
        if (!parent.toString().equals(from) || !id.root().equals(target.root()) || id.contains(target))
            throw new FileNotFoundException("Invalid folder move");
        var moved = use(id, true, null, (tree, share) -> tree.metadata(LinuxTree.MOVE, id, target.path()));
        changed(parent);
        changed(target);
        return target.child(id.name(), moved.inode()).toString();
    }
}

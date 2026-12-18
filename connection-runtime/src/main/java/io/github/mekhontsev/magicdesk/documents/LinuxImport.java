package io.github.mekhontsev.magicdesk.documents;

import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import io.github.mekhontsev.magicdesk.ContentStreamCopy;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** One unpublished guest directory, one file helper per batch, no terminal or Android mounts. */
public final class LinuxImport {
    private LinuxImport() {}

    public interface Source { InputStream open() throws IOException; }
    public record Item(String name, Source source) {
        public Item { LinuxDocumentId.requireName(name); }
    }

    /** A retry resumes by position, not filename: several sources can propose the same name. */
    public static List<Item> remaining(List<Item> items, int saved) {
        if (saved<0 || saved>=items.size()) throw new IllegalArgumentException("No remaining share items");
        return List.copyOf(items.subList(saved,items.size()));
    }

    public static String suggested(String name, String fallback) {
        if (name==null || name.isBlank() || name.startsWith(".") || name.contains("\\")
                || name.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c)==Character.FORMAT))
            return fallback;
        try { LinuxDocumentId.requireName(name); return name; }
        catch (IllegalArgumentException invalid) { return fallback; }
    }

    static String numbered(String name, int number) {
        if (number==0) return name;
        int dot=name.lastIndexOf('.');
        if (dot<=0 || name.length()-dot>32) dot=name.length();
        String suffix=" ("+number+")"+name.substring(dot);
        while (dot>0 && (name.substring(0,dot)+suffix).getBytes(StandardCharsets.UTF_8).length>255)
            dot=name.offsetByCodePoints(dot,-1);
        return name.substring(0,dot)+suffix;
    }

    public static void save(LinuxFileExecutor executor, String user, String directory, List<Item> items,
            CancellationSignal cancellation, Consumer<String> saved) throws IOException {
        var target=new LinuxShare(UUID.randomUUID().toString(),FolderMounts.INDEPENDENT,"Import",directory,user,true,0);
        var root=new LinuxDocumentId(target.id(),".");
        cancellation.throwIfCanceled();
        try (var session=new LinuxShareSession(target)) {
            // Cancellation may interrupt the source, but the control channel must survive for rollback.
            session.use(scope -> executor,null,tree -> {
                for (var item : items) {
                    cancellation.throwIfCanceled();
                    String staging=".incoming-"+UUID.randomUUID();
                    var created=tree.metadata(LinuxTree.CREATE,root,staging);
                    var file=root.child(staging,created.inode());
                    try {
                        try (var input=item.source().open();
                             var output=new ParcelFileDescriptor.AutoCloseOutputStream(tree.open(file,LinuxTree.WRITE))) {
                            if (input==null) throw new IOException("Missing share content");
                            cancellation.setOnCancelListener(() -> {
                                try { input.close(); } catch (IOException ignored) { }
                            });
                            try { ContentStreamCopy.copy(input,output,cancellation::isCanceled,Long.MAX_VALUE); }
                            finally { cancellation.setOnCancelListener(null); }
                        }
                        for (int attempt=0;;attempt++) {
                            cancellation.throwIfCanceled();
                            String name=numbered(item.name(),attempt);
                            try {
                                tree.metadata(LinuxTree.RENAME,file,name);
                                saved.accept(name);
                                break;
                            } catch (GuestFileChannel.Rejected conflict) {
                                if (conflict.errno!=android.system.OsConstants.EEXIST || attempt>=999) throw conflict;
                            }
                        }
                    } catch (IOException | RuntimeException error) {
                        try { tree.metadata(LinuxTree.DELETE,file,null); }
                        catch (IOException cleanup) { error.addSuppressed(cleanup); }
                        throw error;
                    }
                }
                return null;
            });
        }
    }
}

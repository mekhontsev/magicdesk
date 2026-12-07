package io.github.mekhontsev.magicdesk.guestapp;

import android.content.ContentResolver;
import android.net.Uri;
import android.provider.DocumentsContract;
import io.github.mekhontsev.magicdesk.OperationResources;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;

/** Publishes the installed APK and current guest backup as new documents in the selected tree. */
final class CapsuleExportFolder {
    static void write(ContentResolver resolver,Uri tree,String label,Path cache,Path store,Path installedApk,
            EnvironmentArchives.Command command,OperationResources resources) throws Exception {
        Uri parent=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
        var created=new ArrayList<Uri>(2);
        String name=label.replaceAll("[/\\\\\\p{Cntrl}]","_").trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) name="Linux";
        try {
            EnvironmentArchives.exportCapsule(cache,store,installedApk,
                    document(resolver,parent,created,name+".tar.zst","application/zstd"),
                    document(resolver,parent,created,name+".apk","application/vnd.android.package-archive"),
                    command,resources);
        } catch (Exception failure) {
            for (Uri file:created) {
                try {
                    if (!DocumentsContract.deleteDocument(resolver,file)) throw new IOException("Cannot remove partial export: "+file);
                } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
            }
            throw failure;
        }
    }

    private static EnvironmentArchives.Destination document(ContentResolver resolver,Uri parent,ArrayList<Uri> created,
            String name,String mime) {
        return () -> {
            Uri file=DocumentsContract.createDocument(resolver,parent,mime,name);
            if (file==null) throw new IOException("Cannot create "+name);
            created.add(file);
            return resolver.openOutputStream(file,"w");
        };
    }
    private CapsuleExportFolder() { }
}

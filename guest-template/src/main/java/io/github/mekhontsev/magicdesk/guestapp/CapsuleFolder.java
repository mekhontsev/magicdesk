package io.github.mekhontsev.magicdesk.guestapp;

import android.content.ContentResolver;
import android.net.Uri;
import io.github.mekhontsev.magicdesk.CapsuleType;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import io.github.mekhontsev.magicdesk.OperationResources;
import io.github.mekhontsev.magicdesk.RuntimeDataPaths;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Set;

/** SAF supplies documents, never paths. Neither an APK nor archive names come from the manifest. */
record CapsuleFolder(ContentResolver resolver,Uri tree) {
    void write(String label,Path cache,RuntimeDataPaths paths,Path installedApk,CapsuleManifest manifest,
            EnvironmentArchives.Command command,OperationResources resources) throws Exception {
        Uri parent=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
        String name=label.replaceAll("[/\\\\\\p{Cntrl}]","_").trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) name="Capsule";
        Uri folder=DocumentsContract.createDocument(resolver,parent,Document.MIME_TYPE_DIR,name);
        if (folder==null || folder.equals(parent)) throw new IOException("Cannot create capsule directory");
        try {
            EnvironmentArchives.exportCapsule(cache,paths,installedApk,manifest,
                    file -> () -> {
                        String type=switch(file) {
                            case CapsuleManifest.APK -> "application/vnd.android.package-archive";
                            case CapsuleManifest.FILE -> "application/json";
                            default -> "application/zstd";
                        };
                        Uri created=DocumentsContract.createDocument(resolver,folder,type,file);
                        if (created==null) throw new IOException("Cannot create "+file);
                        try (var cursor=resolver.query(created,new String[]{Document.COLUMN_DISPLAY_NAME},null,null,null)) {
                            if (cursor==null || !cursor.moveToFirst() || !file.equals(cursor.getString(0)))
                                throw new IOException("Storage provider did not preserve "+file);
                        }
                        return resolver.openOutputStream(created,"w");
                    },command,resources);
        } catch (Exception failure) {
            try {
                if (!DocumentsContract.deleteDocument(resolver,folder)) throw new IOException("Cannot remove partial capsule");
            } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    CapsuleManifest read(Path cache,RuntimeDataPaths paths,String packageName,CapsuleType type,EnvironmentArchives.Command command,
            OperationResources resources) throws Exception {
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
        var names=Set.of(CapsuleManifest.FILE,CapsuleManifest.NATIVE,CapsuleManifest.LINUX);
        var documents=new HashMap<String,Uri>();
        try (var cursor=resolver.query(children,new String[]{Document.COLUMN_DISPLAY_NAME,Document.COLUMN_DOCUMENT_ID},
                null,null,null)) {
            if (cursor==null) throw new IOException("Cannot read capsule folder");
            while (cursor.moveToNext()) {
                String name=cursor.getString(0);
                if (name==null || !names.contains(name)) continue;
                var uri=DocumentsContract.buildDocumentUriUsingTree(tree,cursor.getString(1));
                if (documents.put(name,uri)!=null) throw new IOException("Duplicate document: "+name);
            }
        }
        return EnvironmentArchives.restoreCapsule(cache,paths,packageName,type,name -> {
            Uri file=documents.get(name);
            if (file==null) throw new IOException("Missing "+name);
            return () -> resolver.openInputStream(file);
        },command,resources);
    }
}

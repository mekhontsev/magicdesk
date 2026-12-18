package io.github.mekhontsev.magicdesk;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.OpenableColumns;
import java.util.LinkedHashSet;
import java.util.List;

/** A bounded Android share. No content provider is contacted while interpreting the Intent. */
public record SharedContent(List<Uri> files, String text, String html, boolean truncated) {
    static final int MAX_ITEMS=64;

    static SharedContent clip(android.content.ClipData clip) {
        var files=new LinkedHashSet<Uri>();
        String text="",html="";
        int size=clip==null ? 0 : clip.getItemCount();
        for (int i=0;i<Math.min(MAX_ITEMS,size);i++) {
            var item=clip.getItemAt(i);
            if (item.getUri()!=null) files.add(item.getUri());
            if (text.isEmpty() && item.getText()!=null) text=item.getText().toString();
            if (html.isEmpty() && item.getHtmlText()!=null) html=item.getHtmlText();
        }
        return new SharedContent(List.copyOf(files),text,html,size>MAX_ITEMS);
    }

    SharedContent merge(List<Uri> streams, String plain, String rich) {
        int size=streams==null ? 0 : streams.size();
        boolean incomplete=truncated || size>MAX_ITEMS;
        var merged=new LinkedHashSet<>(files);
        for (int i=0;i<Math.min(MAX_ITEMS,size);i++) {
            Uri uri=streams.get(i);
            if (uri==null || merged.contains(uri)) continue;
            if (merged.size()==MAX_ITEMS) incomplete=true;
            else merged.add(uri);
        }
        return new SharedContent(List.copyOf(merged),plain==null || plain.isEmpty() ? text : plain,
                rich==null || rich.isEmpty() ? html : rich,incomplete);
    }

    public static SharedContent receive(Intent intent) {
        if (!Intent.ACTION_SEND.equals(intent.getAction()) && !Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction()))
            throw new IllegalArgumentException("Expected a share");
        var text=intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        var content=clip(intent.getClipData()).merge(TypedExtras.streams(intent),
                text==null ? "" : text.toString(),intent.getStringExtra(Intent.EXTRA_HTML_TEXT));
        if (content.truncated || content.files.isEmpty() && content.text.isEmpty() && content.html.isEmpty())
            throw new IllegalArgumentException("Incomplete share");
        return content;
    }

    public void requireReadGrants(Context context) {
        for (Uri uri : files) {
            if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()) || uri.getAuthority()==null
                    || uri.getAuthority().contains("@") || uri.getAuthority().equals(context.getPackageName()+".linux.documents")
                    || context.checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION)!=PackageManager.PERMISSION_GRANTED)
                throw new SecurityException("Expected a readable shared content URI");
        }
    }

    public static String displayName(ContentResolver resolver, Uri uri, String fallback, CancellationSignal cancellation) {
        try (var cursor=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null,cancellation)) {
            if (cursor!=null && cursor.moveToFirst()) {
                int column=cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column>=0 && !cursor.isNull(column)) return cursor.getString(column);
            }
        } catch (RuntimeException ignored) {
            // Providers are not required to expose OpenableColumns.
            if (cancellation!=null) cancellation.throwIfCanceled();
        }
        return fallback;
    }
}

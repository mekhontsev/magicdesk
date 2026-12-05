package io.github.mekhontsev.magicdesk;

import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;

import java.util.ArrayList;

/** Converts shared Android content to explicit user-facing Intent contracts. */
final class AndroidContentIntentAdapter {
    private AndroidContentIntentAdapter() {
    }

    static Intent open(final AndroidContentPayload payload) {
        final Uri uri = payload == null ? null : payload.openUri();
        if (uri == null) {
            return null;
        }
        final Intent intent = new Intent(Intent.ACTION_VIEW);
        if (payload.hasUris()) {
            intent.setDataAndType(uri, payload.preferredMimeType());
            intent.setClipData(payload.toClipData());
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            intent.setData(uri).addCategory(Intent.CATEGORY_BROWSABLE);
        }
        return intent;
    }

    static Intent share(final AndroidContentPayload payload) {
        if (payload == null || !payload.canShare()) {
            return null;
        }
        final int count = payload.uriItems.size();
        final Intent intent = new Intent(
                count > 1
                        ? Intent.ACTION_SEND_MULTIPLE : Intent.ACTION_SEND)
                .setType(payload.preferredMimeType());
        final String plainText = payload.hasText() ? payload.plainText() : null;
        final ClipData clip = payload.toClipData(plainText);
        if (plainText != null) intent.putExtra(Intent.EXTRA_TEXT, plainText);
        if (!payload.htmlText.isEmpty()) {
            intent.putExtra(Intent.EXTRA_HTML_TEXT, payload.htmlText);
        }
        if (!payload.subject.isEmpty()) {
            intent.putExtra(Intent.EXTRA_SUBJECT, payload.subject);
        }
        if (count == 1) {
            intent.putExtra(Intent.EXTRA_STREAM, payload.uriItems.get(0).uri);
        } else if (count > 1) {
            final ArrayList<Uri> streams = new ArrayList<>(count);
            for (final var item : payload.uriItems) streams.add(item.uri);
            intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, streams);
        }
        intent.setClipData(clip);
        if (count != 0) {
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        return intent;
    }

    static Intent deliver(final AndroidContentPayload payload) {
        if (payload == null || payload.isEmpty()) {
            return null;
        }
        if (payload.uriItems.size() == 1 && !payload.hasText()) {
            return open(payload);
        }
        return share(payload);
    }
}

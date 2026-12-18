package io.github.mekhontsev.magicdesk;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Captures scaled window previews through the privileged service, one task at a time and off the
 * UI thread. A task without a fresh frame (hidden, protected or gone) produces no preview.
 */
final class TaskThumbnails {
    private static final String TAG = "MagicDeskThumbnails";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(runnable -> {
        final Thread thread = new Thread(runnable, "MagicDeskThumbnails");
        thread.setDaemon(true);
        return thread;
    });

    interface Listener {
        /** Called on the capture thread. */
        void onPreview(int taskId, Bitmap preview);
    }

    private TaskThumbnails() {
    }

    static void load(final TaskPreviewSession<Bitmap> session, final List<Integer> taskIds,
            final int maxWidth, final int maxHeight, final Listener listener) {
        if (taskIds.isEmpty()) {
            return;
        }
        IO.execute(() -> {
            for (final Integer taskId : taskIds) {
                if (!session.isOpen()) {
                    return;
                }
                final Bitmap preview = capture(taskId.intValue(), maxWidth, maxHeight);
                if (preview != null) {
                    listener.onPreview(taskId.intValue(), preview);
                }
            }
        });
    }

    private static Bitmap capture(final int taskId, final int maxWidth, final int maxHeight) {
        try (TaskCapture capture = ShellAccess.openTaskCapture(taskId, null, maxWidth, maxHeight, null, false);
             InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(capture.png)) {
            return BitmapFactory.decodeStream(input);
        } catch (IOException | RuntimeException error) {
            Log.d(TAG, "no preview for task=" + taskId + ": " + error.getMessage());
            return null;
        }
    }
}

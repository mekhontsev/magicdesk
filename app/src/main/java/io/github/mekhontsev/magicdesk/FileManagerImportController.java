package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.net.Uri;
import android.view.DragAndDropPermissions;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;

import org.json.JSONException;
import org.json.JSONObject;

final class FileManagerImportController implements AutoCloseable {
    interface Listener {
        void onImportFinished(AndroidContentPayload source, ContentImportBatch.Result result, Throwable failure);
    }

    private final Activity mActivity;
    private final ExecutorService mWorker;
    private final ContentRequestScope mImports;
    private final FileManagerOperationController mOperations;
    private final Listener mListener;
    private volatile boolean mClosed;
    private boolean mPickerOpening;
    private String mPickerRequestId;

    FileManagerImportController(
            final Activity activity,
            final ExecutorService worker,
            final FileManagerOperationController operations,
            final Listener listener) {
        mActivity = activity;
        mWorker = worker;
        mImports = new ContentRequestScope(worker);
        mOperations = operations;
        mListener = listener;
    }

    void chooseFiles(final String destination, final int displayId) {
        if (mClosed || mPickerOpening || mPickerRequestId != null || mOperations.isBusy()) {
            return;
        }
        mPickerOpening = true;
        try {
            mWorker.execute(() -> {
                if (mClosed) {
                    return;
                }
                try {
                    final JSONObject parameters = new JSONObject()
                            .put("mimeType", "*/*")
                            .put("multiple", true)
                            .put("mode", DesktopLaunchMode.WINDOWED.wireName)
                            .put("instance", DesktopTaskInstancePolicy.CREATE_NEW.wireName);
                    final DesktopAutomationResult launched = new AndroidIntegrationGateway(mActivity)
                            .invokeDesktopAction("open-document", parameters, "files", displayId);
                    final String id = (launched.success ? launched.data : launched.observation)
                            .optString("requestId", "");
                    final Throwable failure = launched.success ? null : new IOException(launched.message);
                    mActivity.runOnUiThread(() -> onPickerLaunched(destination, id, failure));
                } catch (IOException | JSONException | RuntimeException failure) {
                    mActivity.runOnUiThread(() -> onPickerLaunched(destination, "", failure));
                }
            });
        } catch (RuntimeException failure) {
            onPickerLaunched(destination, "", failure);
        }
    }

    private void onPickerLaunched(
            final String destination, final String id, final Throwable failure) {
        mPickerOpening = false;
        if (mClosed || failure != null || id.isEmpty()) {
            endPicker(id, null, failure == null && id.isEmpty() && !mClosed
                    ? new IOException("file picker returned no result request") : failure, !mClosed);
            return;
        }
        mPickerRequestId = id;
        AndroidActivityResultStore.whenReady(id, () -> readPickerResult(destination, id));
    }

    private void readPickerResult(final String destination, final String id) {
        if (mClosed) {
            return;
        }
        try {
            mWorker.execute(() -> {
                if (mClosed) {
                    return;
                }
                final AndroidActivityResultStore.ClaimedResult owned = AndroidActivityResultStore.claim(id);
                try {
                    if (owned == null) {
                        throw new IOException("file selection result is no longer available");
                    }
                    final List<Uri> uris = owned.selectedUris(null);
                    mActivity.runOnUiThread(() -> onPickerResult(destination, id, owned, uris, null));
                } catch (IOException | RuntimeException failure) {
                    mActivity.runOnUiThread(() -> onPickerResult(destination, id, owned, null, failure));
                }
            });
        } catch (RuntimeException failure) {
            mActivity.runOnUiThread(() -> onPickerResult(destination, id, null, null, failure));
        }
    }

    private void onPickerResult(
            final String destination, final String id,
            final AndroidActivityResultStore.ClaimedResult owned,
            final List<Uri> uris, final Throwable failure) {
        if (mClosed || !id.equals(mPickerRequestId)) {
            endPicker(id, owned, failure, false);
            return;
        }
        // Ownership passes to the import: closing Files must not revoke a grant
        // underneath its running provider read.
        mPickerRequestId = null;
        if (failure != null || uris == null) {
            endPicker(id, owned, failure, true);
            return;
        }
        try {
            importFiles(destination, uris, null, owned::close);
        } catch (RuntimeException | Error failureToStart) {
            endPicker(id, owned, failureToStart, false);
            throw failureToStart;
        }
    }

    private void endPicker(final String id, final AndroidActivityResultStore.ClaimedResult owned,
                           Throwable failure, final boolean notify) {
        try {
            if (owned != null) owned.close();
            else AndroidActivityResultStore.discard(id);
        } catch (RuntimeException cleanup) {
            if (failure == null) failure = cleanup;
            else if (failure != cleanup) failure.addSuppressed(cleanup);
            if (!notify) android.util.Log.w("MagicDesk", "Could not release file selection", cleanup);
        }
        if (notify && failure != null) mListener.onImportFinished(null, null, failure);
    }

    private void importFiles(
            final String destination,
            final List<Uri> uris,
            final DragAndDropPermissions permissions,
            final Runnable completed) {
        startImport(null, () -> ContentUriTransfer.prepareUris(
                mActivity.getContentResolver(), uris, destination), permissions, completed);
    }

    void importContent(
            final String destination,
            final AndroidContentPayload content,
            final DragAndDropPermissions permissions) {
        if (mClosed || content == null || content.isEmpty()) {
            release(permissions, null);
            return;
        }
        startImport(content, () -> ContentUriTransfer.prepareContent(
                mActivity.getContentResolver(), content, destination), permissions, null);
    }

    private void startImport(
            final AndroidContentPayload source,
            final Supplier<ContentImportBatch<?>> prepare,
            final DragAndDropPermissions permissions, final Runnable completed) {
        if (mClosed) {
            release(permissions, completed);
            return;
        }
        final ContentImportBatch<?> request;
        final boolean accepted;
        try {
            // Freeze the sources before queueing, while the UI owns the incoming grant.
            request = prepare.get();
            accepted = mOperations.beginImport(request.size());
        } catch (RuntimeException failure) {
            try { release(permissions, completed); }
            catch (RuntimeException cleanup) {
                if (failure != cleanup) failure.addSuppressed(cleanup);
            }
            mListener.onImportFinished(source, null, failure);
            return;
        }
        if (!accepted) {
            release(permissions, completed);
            mListener.onImportFinished(source, null,
                    new IOException(mActivity.getString(R.string.file_manager_operation_busy)));
            return;
        }
        mImports.submit(cancelled -> request.run(
                () -> cancelled.getAsBoolean() || mOperations.isImportCancelled(),
                processed -> mOperations.updateImportProgress(processed, request.size())),
                () -> release(permissions, completed)).thenAccept(completion ->
                        onFinished(source, request.finish(completion.value, completion.failure)));
    }

    private void onFinished(final AndroidContentPayload source, final ContentImportBatch.Result result) {
        mActivity.runOnUiThread(() -> {
            if (!mClosed) {
                mOperations.finishImport();
                mListener.onImportFinished(source, result, result.firstFailure);
            }
        });
    }

    @Override
    public void close() {
        mClosed = true;
        try {
            if (mPickerRequestId != null) endPicker(mPickerRequestId, null, null, false);
        } finally {
            mPickerRequestId = null;
            mImports.close();
        }
    }

    private static void release(
            final DragAndDropPermissions permissions, final Runnable completed) {
        try {
            if (permissions != null) {
                permissions.release();
            }
        } finally {
            if (completed != null) {
                completed.run();
            }
        }
    }
}

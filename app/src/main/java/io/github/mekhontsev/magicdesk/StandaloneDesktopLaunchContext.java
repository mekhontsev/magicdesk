package io.github.mekhontsev.magicdesk;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;

/** Launch context for an ordinary destination, independent of the displaying Activity. */
final class StandaloneDesktopLaunchContext implements DesktopLaunchContext {
    private final Context mContext;
    private final ToolLaunchTarget mDestination;
    private final String mUniqueId;
    private final android.os.CancellationSignal mCancellation;

    StandaloneDesktopLaunchContext(Context activity, int displayId, String uniqueId) {
        this(activity, displayId, uniqueId, null);
    }

    StandaloneDesktopLaunchContext(Context activity, int displayId, String uniqueId, android.os.CancellationSignal cancellation) {
        mContext = activity;
        mCancellation = cancellation;
        mDestination = ToolLaunchTarget.display(displayId);
        mUniqueId = uniqueId;
    }

    @Override
    public Context context() {
        return mContext;
    }

    @Override public ToolLaunchTarget destination() {
        return mDestination;
    }

    @Override public String destinationUniqueId() { return mUniqueId; }

    @Override
    public void hideTransientUi() {
    }

    @Override
    public boolean launchAndroid(
            final DesktopLaunchRequest request,
            final Runnable onPrepared,
            final DesktopActivityLaunchResult.Completion completion) {
        if (request.androidLaunch == null && request.androidShortcut == null) { return false; }
        OrdinaryActivityLaunch.requirePresentation(request.presentation);
        TaskCommandQueue.execute(() -> {
            try {
                if (isUnavailable()) throw new IllegalStateException("Launch host has closed");
                InteractiveActivityLaunch.requireDestination(mContext, mDestination.displayId, mUniqueId);
                if (request.androidShortcut != null) {
                    AndroidIntegrationGateway.requireShortcutPresentation(request.presentation);
                    final AndroidShortcutSpec shortcut = request.androidShortcut;
                    AppProfile.requireCurrent(mContext, shortcut.application);
                    OrdinaryActivityLaunch.send(ShellAccess.getShortcutLaunchIntent(
                            shortcut.publisher.packageName, shortcut.shortcutId), mDestination.displayId, request.presentation);
                } else {
                    final Intent source = request.androidLaunch.resolve(mContext.getPackageManager());
                    if (source == null) { throw new IllegalStateException("Activity is unavailable"); }
                    final Intent intent = request.presentation.instancePolicy.applyTo(mContext.getPackageManager(), source);
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    InteractiveActivityLaunch.launch(mContext, intent, request.androidLaunch.delivery,
                            mDestination.displayId, request.presentation);
                }
                onMain(() -> launched(onPrepared, completion));
            } catch (java.io.IOException | RuntimeException error) {
                onMain(() -> failed(request, error, completion));
            }
        });
        return true;
    }

    private void launched(Runnable onPrepared, DesktopActivityLaunchResult.Completion completion) {
        // The handoff has happened. Losing the caller cannot revoke the launch receipt.
        if (onPrepared != null && !isUnavailable()) { onPrepared.run(); }
        if (completion != null) {
            completion.onComplete(DesktopActivityLaunchResult.unmanagedAccepted(mDestination.displayId));
        }
    }

    private void failed(DesktopLaunchRequest request, Throwable error,
            DesktopActivityLaunchResult.Completion completion) {
        if (completion != null) { completion.onComplete(DesktopActivityLaunchResult.failed(error)); }
        else onFailure(request, error);
    }

    @Override
    public boolean isUnavailable() {
        return mCancellation != null && mCancellation.isCanceled() || mContext instanceof Activity activity
                && (activity.isFinishing() || activity.isDestroyed());
    }

    @Override public android.os.CancellationSignal cancellation() { return mCancellation; }

    @Override
    public void onStarted(final DesktopLaunchRequest request) {
    }

    @Override
    public void onCompleted(final DesktopLaunchRequest request) {
    }

    @Override
    public void onUnavailable(final DesktopLaunchRequest request) {
        show(mContext.getString(
                R.string.status_desktop_launch_unavailable,
                request.name));
    }

    @Override
    public void onFailure(
            final DesktopLaunchRequest request,
            final Throwable error) {
        show(mContext.getString(
                R.string.status_desktop_exec_failed,
                request.name));
    }

    private void show(final String message) {
        if (!isUnavailable()) {
            Toast.makeText(
                    mContext, message, Toast.LENGTH_LONG).show();
        }
    }
}

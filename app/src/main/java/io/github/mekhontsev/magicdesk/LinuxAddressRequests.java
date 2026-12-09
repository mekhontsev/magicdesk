package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Log;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Opens web and mail addresses that a presented Linux session requests through OpenURI with
 * Android's handler. Each graphical session owns one instance. A session without a live window
 * cannot open Activities, mirroring Android's background-launch rule, and bursts are bounded.
 */
final class LinuxAddressRequests {
    private static final String TAG = "LinuxAddress";
    static final int MAX_LENGTH = 8192;
    static final int BURST = 3;
    static final long REFILL_MILLIS = 2_000;

    private final Context context;
    private final String sessionName;
    private final Burst burst = new Burst();

    LinuxAddressRequests(final Context context, final String sessionName) {
        this.context = context.getApplicationContext();
        this.sessionName = sessionName;
    }

    /**
     * Main thread. {@code display} is the session's focused or latest live host, or -1.
     * {@code done} receives, once and on the main thread, whether Android dispatched the
     * address; the handler need not have finished loading it.
     */
    void open(final String value, final int display, final Consumer<Boolean> done) {
        final String address;
        try {
            address = normalize(value);
        } catch (IllegalArgumentException rejected) {
            Log.w(TAG, "Rejected address from " + sessionName + ": " + rejected.getMessage());
            done.accept(false);
            return;
        }
        if (display < 0) {
            Log.w(TAG, "Declined address from " + sessionName + ": no window is shown");
            done.accept(false);
            return;
        }
        if (!burst.admit(SystemClock.elapsedRealtime())) {
            Log.w(TAG, "Declined address from " + sessionName + ": too many requests");
            done.accept(false);
            return;
        }
        final Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(address))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        AndroidDesktopActionDispatcher.dispatch(context,
                AndroidDesktopAction.request("open-uri", "linux",
                        AndroidIntegrationRequest.activity(intent, sessionName,
                                DesktopLaunchPresentation.automatic(), false, "", false)),
                display, result -> {
                    if (!result.success) Log.w(TAG, "Android could not open an address from "
                            + sessionName + ": " + result.message);
                    done.accept(result.success);
                });
    }

    /** Token bucket: {@link #BURST} requests, then one per {@link #REFILL_MILLIS}. Main thread. */
    static final class Burst {
        private double tokens = BURST;
        private long updated = Long.MIN_VALUE;

        boolean admit(final long now) {
            if (updated != Long.MIN_VALUE && now > updated) {
                tokens = Math.min(BURST, tokens + (now - updated) / (double) REFILL_MILLIS);
            }
            updated = Math.max(updated, now);
            if (tokens < 1) return false;
            tokens -= 1;
            return true;
        }
    }

    /** Accepts absolute http(s) addresses with a host and no user information, and mailto. */
    static String normalize(final String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("invalid address length");
        }
        if (value.codePoints().anyMatch(c -> c <= ' ' || c == 0x7f || Character.isISOControl(c))) {
            throw new IllegalArgumentException("address contains whitespace or control characters");
        }
        final URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException error) {
            throw new IllegalArgumentException("malformed address", error);
        }
        final String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        final boolean web = (scheme.equals("http") || scheme.equals("https")) && !uri.isOpaque()
                && uri.getHost() != null && !uri.getHost().isEmpty() && uri.getRawUserInfo() == null;
        final boolean mail = scheme.equals("mailto") && uri.isOpaque()
                && !uri.getRawSchemeSpecificPart().isEmpty();
        if (!web && !mail) throw new IllegalArgumentException("unsupported address");
        // Android intent filters match schemes case-sensitively.
        final String normalized = scheme + uri.toASCIIString().substring(scheme.length());
        if (normalized.length() > MAX_LENGTH) throw new IllegalArgumentException("invalid address length");
        return normalized;
    }
}

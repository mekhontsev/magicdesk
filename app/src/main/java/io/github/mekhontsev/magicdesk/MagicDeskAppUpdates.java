package io.github.mekhontsev.magicdesk;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.ParcelFileDescriptor;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/** Durable operation receipts, independent of sockets and of the process being replaced. */
final class MagicDeskAppUpdates {
    private static final String STORE = "mcp-app-updates";
    private static final int HISTORY_LIMIT = 16;

    private MagicDeskAppUpdates() { }

    static synchronized JSONObject start(Context context, JSONObject args, UiAutomation ui,
            AutomationFileTransfers transfers) throws IOException, JSONException {
        if (args.has("path") == args.has("uploadId")) throw new IllegalArgumentException("choose path or uploadId");
        final String id = AutomationJsonArguments.identifier("updateId", args.getString("updateId"));
        final String sha = AutomationFileTransfers.digestArgument(args.getString("sha256"));
        final JSONObject previous = status(context, id);
        if (!previous.getString("state").equals("unknown")) {
            if (!sha.equals(previous.optString("sha256"))) throw new IllegalArgumentException("updateId belongs to another APK");
            return previous;
        }
        if (DesktopEngine.hasAny() || DesktopSelfTestRunState.isActive()) {
            throw new IllegalArgumentException("close desktop and finish self-test cleanup before updating MagicDesk");
        }
        requireStableInput();
        final SharedPreferences preferences = preferences(context);
        final int userId = AppProfile.current(context).userId;
        reserve(context, preferences);
        final JSONObject receipt = new JSONObject().put("updateId", id).put("sha256", sha)
                .put("previousInstanceId", AutomationDeviceState.INSTANCE_ID)
                .put("state", "preparing").put("createdAt", System.currentTimeMillis());
        save(preferences, receipt);
        int stagedSession = -1;
        boolean handedOff = false;
        try {
            try (var apk = args.has("uploadId")
                    ? transfers.takeUpload(args.getString("uploadId"), sha, ShellAutomationTransferStorage::openReadOnly)
                    : ShellAutomationTransferStorage.openReadOnly(args.getString("path"))) {
                final StagedAppUpdate staged = ShellAccess.prepareMagicDeskUpdate(apk, sha, userId);
                if (staged == null || staged.sessionId < 0) throw new IOException("missing installer session");
                stagedSession = staged.sessionId;
                AppUpdateReceipt.submitted(receipt, staged);
            }
            try (ParcelFileDescriptor output = ParcelFileDescriptor.open(resultFile(context, id),
                    ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE
                            | ParcelFileDescriptor.MODE_WRITE_ONLY)) {
                final var power = AutomationMainThread.read(() -> ui.updatePowerState(ControlActivity.blackScreenEnabled()));
                save(preferences, receipt);
                AppUpdateWorkerConnection.begin(stagedSession, userId, id, output, power);
                handedOff = true;
            }
        } catch (IOException | JSONException | RuntimeException error) {
            // A Binder disconnect during commit is not evidence that installation failed.
            final boolean uncertain = handedOff || error instanceof AppUpdateWorkerConnection.HandoffException handoff
                    && handoff.mayHaveStarted;
            if (!uncertain && stagedSession >= 0) {
                try { ShellAccess.abandonMagicDeskUpdate(stagedSession, userId); }
                catch (IOException cleanup) { error.addSuppressed(cleanup); }
            }
            receipt.put("state", uncertain ? "submission_unknown" : "failed")
                    .put("detail", AppUpdateReceipt.diagnostic(ShellAccess.usefulMessage(error)));
            save(preferences, receipt);
        }
        return status(context, id);
    }

    // Replacement kills the virtual display owner. Binder death cannot provide
    // the normal route-release barrier before Android retires its viewport.
    private static void requireStableInput() throws IOException {
        int target = MagicDeskRuntime.inputDisplayId();
        if (MagicDeskRuntime.inputTransitioning()) {
            throw new IllegalStateException("finish display input changes before updating MagicDesk");
        }
        if (target > 0 && DesktopDisplayCatalog.require(target, null).owned) {
            throw new IllegalArgumentException("release input on the owned display before updating MagicDesk");
        }
    }

    // Installation is a historical fact. A later update may already be serving this request.
    static JSONObject observe(Context context, String id) throws JSONException, IOException {
        JSONObject receipt = status(context, id);
        if ("installed".equals(receipt.getString("state"))) {
            receipt.put("runningApp", AutomationDeviceState.appJson(context)
                    .put("apkSha256", RunningApk.digest(context)));
        }
        return receipt;
    }

    // The loaded base APK is immutable for this process. Never hash it on startup,
    // during ordinary state requests or under the installer receipt lock.
    private static final class RunningApk {
        private static String sha256;
        static synchronized String digest(Context context) throws IOException {
            if (sha256 == null)
                sha256 = AutomationFileTransfers.digest(new FileInputStream(context.getPackageCodePath()));
            return sha256;
        }
    }

    private static synchronized JSONObject status(Context context, String id) throws JSONException {
        AutomationJsonArguments.identifier("updateId", id);
        final String saved = preferences(context).getString(id, null);
        if (saved == null) return new JSONObject().put("updateId", id).put("state", "unknown");
        final JSONObject receipt = AppUpdateReceipt.fromStored(saved);
        if (!receipt.has("sessionId")) return receipt;
        final File file = resultFile(context, id);
        if (file.isFile()) {
            try (var in = new FileInputStream(file)) {
                AppUpdateReceipt.readInto(receipt, in);
            } catch (IOException | JSONException error) {
                // A damaged worker receipt is not evidence about the installer outcome.
                receipt.put("receiptError", error.getMessage());
            }
        }
        return receipt;
    }

    static void requireInstalled(Context context, String id, int session, boolean restorePower) {
        try {
            AppUpdateReceipt.requireHandoff(status(context, id), session, restorePower);
        } catch (JSONException error) {
            throw new IllegalStateException("invalid update receipt", error);
        }
    }

    private static File resultFile(Context context, String id) {
        return new File(context.getFilesDir(), "app-update-" + id + ".result");
    }

    private static SharedPreferences preferences(Context context) { return context.getSharedPreferences(STORE, Context.MODE_PRIVATE); }

    private static void save(SharedPreferences preferences, JSONObject receipt) throws IOException, JSONException {
        if (!preferences.edit().putString(receipt.getString("updateId"), receipt.toString()).commit()) {
            throw new IOException("cannot persist update receipt");
        }
    }

    private static void reserve(Context context, SharedPreferences preferences) throws JSONException, IOException {
        var history = new ArrayList<JSONObject>();
        for (String key : preferences.getAll().keySet()) {
            var receipt = status(context, key);
            if (!key.equals(receipt.getString("updateId"))) throw new IOException("mismatched update receipt");
            history.add(receipt);
        }
        for (String id : evictions(history)) {
            if (!preferences.edit().remove(id).commit()) throw new IOException("cannot prune update receipts");
            final File file = resultFile(context, id);
            if (file.exists() && !file.delete()) throw new IOException("cannot prune worker receipt");
        }
    }

    static List<String> evictions(List<JSONObject> history) throws IOException, JSONException {
        int needed = history.size() + 1 - HISTORY_LIMIT;
        var finished = new ArrayList<JSONObject>();
        for (var receipt : history) {
            String state = receipt.getString("state");
            if (state.equals("submitted") || state.equals("submission_unknown"))
                throw new IllegalStateException("another update is pending: " + receipt.getString("updateId"));
            if (needed > 0 && Set.of("installed", "failed", "user_action_required").contains(state)
                    && !"pending".equals(receipt.optString("powerRestore"))) finished.add(receipt);
        }
        if (needed <= 0) return List.of();
        if (finished.size() < needed) throw new IOException("too many unfinished update requests");
        // SharedPreferences has no ordering contract. Never evict by key traversal order.
        return finished.stream().sorted(Comparator.comparingLong((JSONObject r) -> r.optLong("createdAt"))
                .thenComparing(r -> r.optString("updateId"))).limit(needed).map(r -> r.optString("updateId")).toList();
    }
}

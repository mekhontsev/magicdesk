package io.github.mekhontsev.magicdesk;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** One bounded, checksummed worker result; partial writes never become installer success. */
final class AppUpdateReceipt {
    static final int MAX_BYTES = 8192;

    private AppUpdateReceipt() { }

    static String diagnostic(String message) {
        // Two diagnostics share the frame with fixed keys, bounded identifiers and scalar status.
        // A JSON escape needs at most six bytes per UTF-16 code unit.
        return BoundedText.prefix(message, (MAX_BYTES - 512) / (2 * 6));
    }

    static void submitted(JSONObject receipt, StagedAppUpdate staged) throws JSONException {
        receipt.put("sessionId", staged.sessionId).put("versionCode", staged.versionCode)
                .put("versionName", staged.versionName).put("state", "submitted");
    }

    static JSONObject fromStored(String saved) throws JSONException {
        final JSONObject receipt = new JSONObject(saved);
        // The store serializes start and status. A reader cannot see a live preparation;
        // the submit marker is durable before the first call that can start installation.
        if ("preparing".equals(receipt.getString("state"))) {
            receipt.put("state", "failed").put("detail", "update preparation interrupted before submission");
        }
        return receipt;
    }

    static void requireHandoff(JSONObject receipt, int session, boolean restorePower) {
        if (session < 0 || receipt.optInt("sessionId", -1) != session || receipt.has("receiptError")
                || !"installed".equals(receipt.optString("state"))
                || !(restorePower ? "pending" : "not_requested").equals(receipt.optString("powerRestore")))
            throw new IllegalStateException("unconfirmed update handoff");
    }

    static void merge(JSONObject receipt, JSONObject result) throws IOException, JSONException {
        if (!receipt.getString("updateId").equals(result.getString("updateId"))
                || receipt.getInt("sessionId") != result.getInt("sessionId")) {
            throw new IOException("worker receipt belongs to another update");
        }
        final String state = result.getString("state");
        if (!java.util.Set.of("installed", "failed", "user_action_required", "completion_unknown").contains(state)) {
            throw new IOException("invalid worker result state");
        }
        final Integer installerStatus = result.has("installerStatus") ? result.getInt("installerStatus") : null;
        final String power = result.has("powerRestore") ? result.getString("powerRestore") : null;
        if (power != null && !java.util.Set.of("pending", "restored", "failed", "not_requested").contains(power)) {
            throw new IOException("invalid update power restoration state");
        }
        // status() retains and reports the original receipt when a worker result is invalid.
        receipt.put("state", state).put("detail", result.optString("detail"));
        if (installerStatus != null) receipt.put("installerStatus", installerStatus);
        if (power != null) {
            receipt.put("powerRestore", power).put("powerRestoreError", result.optString("powerRestoreError"));
        }
        if (result.has("runtimeStartError")) receipt.put("runtimeStartError", result.optString("runtimeStartError"));
    }

    static void write(OutputStream stream, JSONObject result) throws IOException {
        final byte[] bytes = result.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("update receipt exceeds size limit");
        final DataOutputStream out = new DataOutputStream(stream);
        out.writeInt(bytes.length);
        out.write(bytes);
        out.write(digest(bytes));
        out.flush();
    }

    static JSONObject read(InputStream stream) throws IOException, JSONException {
        final DataInputStream in = new DataInputStream(stream);
        try {
            final int length = in.readInt();
            if (length <= 0 || length > MAX_BYTES) throw new IOException("invalid update receipt size");
            final byte[] bytes = new byte[length];
            in.readFully(bytes);
            final byte[] expected = new byte[32];
            in.readFully(expected);
            if (!MessageDigest.isEqual(expected, digest(bytes))) {
                throw new IOException("invalid update receipt digest");
            }
            return new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        } catch (EOFException pending) {
            return null;
        }
    }

    static void readInto(JSONObject receipt, InputStream stream) throws IOException, JSONException {
        final JSONObject installation = read(stream);
        if (installation == null) return;
        merge(receipt, installation);
        if (!"installed".equals(receipt.getString("state"))) return;
        final JSONObject resume = read(stream);
        if (resume == null) return;
        if (!"installed".equals(resume.getString("state"))) {
            throw new IOException("resume receipt contradicts completed installation");
        }
        merge(receipt, resume);
    }

    private static byte[] digest(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException error) {
            throw new AssertionError(error);
        }
    }
}

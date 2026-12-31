package io.github.mekhontsev.magicdesk;

import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;

import static org.junit.Assert.*;

public final class AppUpdateReceiptTest {
    private JSONObject result(String state) throws Exception {
        return new JSONObject().put("updateId", "0123456789abcdef")
                .put("sessionId", 17).put("state", state).put("detail", "installer result");
    }

    private byte[] encode(JSONObject result) throws Exception {
        final var out = new ByteArrayOutputStream();
        AppUpdateReceipt.write(out, result);
        return out.toByteArray();
    }

    @Test public void resumeNeedsTheInstalledSessionAndMatchingPowerClaim() throws Exception {
        var receipt = result("submitted").put("powerRestore", "pending");
        assertThrows(IllegalStateException.class, () -> AppUpdateReceipt.requireHandoff(receipt, 17, true));
        receipt.put("state", "installed");
        AppUpdateReceipt.requireHandoff(receipt, 17, true);
        assertThrows(IllegalStateException.class, () -> AppUpdateReceipt.requireHandoff(receipt, 18, true));
        assertThrows(IllegalStateException.class, () -> AppUpdateReceipt.requireHandoff(receipt, 17, false));
        receipt.put("powerRestore", "restored");
        assertThrows(IllegalStateException.class, () -> AppUpdateReceipt.requireHandoff(receipt, 17, true));
        receipt.put("powerRestore", "not_requested");
        AppUpdateReceipt.requireHandoff(receipt, 17, false);
        receipt.put("receiptError", "bad frame");
        assertThrows(IllegalStateException.class, () -> AppUpdateReceipt.requireHandoff(receipt, 17, false));
    }

    @Test public void preservesResultAcrossProcessReplacement() throws Exception {
        final JSONObject completed = result("installed").put("installerStatus", 0);
        final JSONObject receipt = result("submitted").put("versionCode", 193).put("sha256", "expected")
                .put("previousInstanceId", "submitter");
        AppUpdateReceipt.merge(receipt, AppUpdateReceipt.read(new ByteArrayInputStream(encode(completed))));
        assertEquals("submitter", receipt.getString("previousInstanceId"));
        assertEquals("installed", receipt.getString("state"));
        assertEquals(193, receipt.getInt("versionCode"));
        assertEquals("expected", receipt.getString("sha256"));
        assertEquals(0, receipt.getInt("installerStatus"));
    }

    @Test public void updateAdmissionPreservesRecentAndUnsettledReceipts() throws Exception {
        var history = new java.util.ArrayList<JSONObject>();
        for (int i = 15; i >= 0; --i)
            history.add(result("installed").put("updateId", "update-" + i).put("createdAt", i));
        history.get(15).put("state", "completion_unknown");
        history.get(14).put("powerRestore", "pending");
        assertEquals(java.util.List.of("update-2"), MagicDeskAppUpdates.evictions(history));
        java.util.Collections.reverse(history);
        assertEquals(java.util.List.of("update-2"), MagicDeskAppUpdates.evictions(history));
        history.remove(2);
        assertTrue(MagicDeskAppUpdates.evictions(history).isEmpty());
        history.add(result("submission_unknown"));
        assertThrows(IllegalStateException.class, () -> MagicDeskAppUpdates.evictions(history));
        for (var item : history) item.put("state", "completion_unknown");
        assertThrows(IOException.class, () -> MagicDeskAppUpdates.evictions(history));
    }

    @Test public void powerRestoreDoesNotChangeInstallationOutcome() throws Exception {
        for (String power : new String[] {"pending", "restored", "failed", "not_requested"}) {
            var receipt = result("submitted");
            var installed = result("installed").put("powerRestore", power).put("powerRestoreError", "detail");
            AppUpdateReceipt.merge(receipt, AppUpdateReceipt.read(new ByteArrayInputStream(encode(installed))));
            assertEquals("installed", receipt.getString("state"));
            assertEquals(power, receipt.getString("powerRestore"));
            assertEquals("detail", receipt.getString("powerRestoreError"));
        }
        assertThrows(IOException.class, () -> AppUpdateReceipt.merge(result("submitted"),
                result("installed").put("powerRestore", "invalid")));
    }

    @Test public void everyIncompletePrefixIsStillPending() throws Exception {
        final byte[] bytes = encode(result("installed"));
        for (int size = 0; size < bytes.length; size++) {
            assertNull("prefix=" + size, AppUpdateReceipt.read(
                    new ByteArrayInputStream(Arrays.copyOf(bytes, size))));
        }
    }

    @Test public void submissionNeedsTheSessionIdentityNotAnOptionalApkLabel() throws Exception {
        var staged = new StagedAppUpdate();
        staged.sessionId = 71;
        staged.versionCode = 4_294_967_301L;
        var receipt = result("preparing");
        AppUpdateReceipt.submitted(receipt, staged);
        assertEquals("submitted", receipt.getString("state"));
        assertEquals(71, receipt.getInt("sessionId"));
        assertEquals(staged.versionCode, receipt.getLong("versionCode"));
        assertFalse(receipt.has("versionName"));
        staged.versionName = "example";
        AppUpdateReceipt.submitted(receipt, staged);
        assertEquals("example", receipt.getString("versionName"));
    }

    @Test public void partialResumeWriteNeverLosesTheDurableInstallFrame() throws Exception {
        var stream = new ByteArrayOutputStream();
        AppUpdateReceipt.write(stream, result("installed").put("powerRestore", "pending"));
        int first = stream.size();
        AppUpdateReceipt.write(stream, result("installed").put("powerRestore", "restored"));
        byte[] bytes = stream.toByteArray();
        for (int n = first; n <= bytes.length; n++) {
            var receipt = result("submitted");
            AppUpdateReceipt.readInto(receipt, new ByteArrayInputStream(bytes, 0, n));
            assertEquals("installed", receipt.getString("state"));
            assertEquals(n == bytes.length ? "restored" : "pending", receipt.getString("powerRestore"));
        }
        bytes[bytes.length - 1] ^= 1;
        var receipt = result("submitted");
        assertThrows(IOException.class, () -> AppUpdateReceipt.readInto(receipt, new ByteArrayInputStream(bytes)));
        assertEquals("installed", receipt.getString("state"));
        assertEquals("pending", receipt.getString("powerRestore"));
        stream.reset();
        stream.write(bytes, 0, first);
        AppUpdateReceipt.write(stream, result("failed"));
        assertThrows(IOException.class, () -> AppUpdateReceipt.readInto(receipt,
                new ByteArrayInputStream(stream.toByteArray())));
        assertEquals("installed", receipt.getString("state"));
    }

    @Test public void rejectedResultNeverPartiallyPublishesAnInstallerOutcome() throws Exception {
        var receipt = result("submitted").put("detail", "waiting");
        String before = receipt.toString();
        assertThrows(IOException.class, () -> AppUpdateReceipt.merge(receipt,
                result("installed").put("installerStatus", 0).put("powerRestore", "invalid")));
        assertEquals(before, receipt.toString());
        assertThrows(org.json.JSONException.class, () -> AppUpdateReceipt.merge(receipt,
                result("installed").put("installerStatus", "invalid")));
        assertEquals(before, receipt.toString());
    }

    @Test public void detectsCorruption() throws Exception {
        final byte[] bytes = encode(result("installed"));
        bytes[8] ^= 1;
        assertThrows(IOException.class, () -> AppUpdateReceipt.read(new ByteArrayInputStream(bytes)));
    }

    @Test public void interruptedPreparationIsTerminalButSubmissionIsNotReclassified() throws Exception {
        String id = "0123456789abcdef";
        var saved = new JSONObject().put("updateId", id).put("sha256", "same").put("state", "preparing");
        var recovered = AppUpdateReceipt.fromStored(saved.toString());
        assertEquals("failed", recovered.getString("state"));
        assertEquals(id, recovered.getString("updateId"));
        assertEquals("same", recovered.getString("sha256"));
        for (String state : new String[]{"submitted", "submission_unknown", "installed", "failed"}) {
            saved.put("state", state).put("sessionId", 103);
            assertEquals(saved.toString(), AppUpdateReceipt.fromStored(saved.toString()).toString());
        }
    }

    @Test public void bothDiagnosticsFitEvenWhenJsonEscapesEveryCodeUnit() throws Exception {
        String text = "\u0001".repeat(10000);
        String detail = AppUpdateReceipt.diagnostic(text);
        assertFalse(detail.isEmpty());
        assertTrue(text.startsWith(detail));
        var full = result("user_action_required").put("updateId", "x".repeat(64))
                .put("sessionId", Integer.MAX_VALUE).put("installerStatus", Integer.MIN_VALUE)
                .put("detail", detail).put("powerRestore", "failed").put("powerRestoreError", detail);
        var decoded = AppUpdateReceipt.read(new ByteArrayInputStream(encode(full)));
        assertEquals(detail, decoded.getString("detail"));
        assertEquals(detail, decoded.getString("powerRestoreError"));
        full.put("state", "installed").put("runtimeStartError", detail).put("powerRestoreError", "runtime restart failed");
        var receipt = new JSONObject().put("updateId", full.getString("updateId"))
                .put("sessionId", full.getInt("sessionId")).put("state", "submitted");
        AppUpdateReceipt.readInto(receipt, new ByteArrayInputStream(encode(full)));
        assertEquals(detail, receipt.getString("runtimeStartError"));
        String prefix = "x".repeat(detail.length() - 1);
        assertEquals(prefix, AppUpdateReceipt.diagnostic(prefix + "\ud83d\ude00"));
        assertEquals("", AppUpdateReceipt.diagnostic(null));
    }

    @Test public void rejectsUnboundedReceipts() throws Exception {
        assertThrows(IOException.class, () -> encode(result("failed").put("detail", "x".repeat(9000))));
        assertThrows(IOException.class, () -> AppUpdateReceipt.read(
                new ByteArrayInputStream(new byte[] {127, -1, -1, -1})));
    }

    @Test public void rejectsMismatchedOperationAndSession() throws Exception {
        assertThrows(IOException.class, () -> AppUpdateReceipt.merge(result("submitted"),
                result("installed").put("updateId", "different-operation")));
        assertThrows(IOException.class, () -> AppUpdateReceipt.merge(result("submitted"),
                result("installed").put("sessionId", 18)));
    }

    @Test public void preservesInstallerFailureAndUncertainty() throws Exception {
        for (String state : new String[] {"failed", "user_action_required", "completion_unknown"}) {
            final JSONObject receipt = result("submitted");
            AppUpdateReceipt.merge(receipt, AppUpdateReceipt.read(new ByteArrayInputStream(encode(result(state)))));
            assertEquals(state, receipt.getString("state"));
            assertFalse(receipt.has("installerStatus"));
        }
        assertThrows(IOException.class, () -> AppUpdateReceipt.merge(result("submitted"), result("made-up")));
    }
}

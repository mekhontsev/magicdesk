package io.github.mekhontsev.magicdesk;

import org.json.JSONException;
import org.json.JSONObject;

/** Bounded process-local routing diagnostics for semantic window requests. */
final class DesktopWindowTransitionDiagnostics {
    private static long sRequests;
    private static long sAccepted;
    private static long sDeclined;
    private static String sLastOperation = "none";
    private static int sLastDisplayId = -1;
    private static int sLastTaskId = -1;

    private DesktopWindowTransitionDiagnostics() {
    }

    static synchronized void recordSubmission(
            final DesktopWindowTransitionRequest request,
            final boolean accepted) {
        sRequests++;
        if (accepted) {
            sAccepted++;
        } else {
            sDeclined++;
        }
        sLastOperation = request.operation.wireName;
        sLastDisplayId = request.displayId;
        sLastTaskId = request.taskId;
    }

    static synchronized Snapshot snapshot() {
        return new Snapshot(sRequests, sAccepted, sDeclined, sLastOperation, sLastDisplayId, sLastTaskId,
                DesktopWindowTransitionProvenance.snapshot());
    }

    record Snapshot(long requests, long accepted, long declined, String operation, int displayId, int taskId,
            DesktopWindowTransitionProvenance.Snapshot provenance) {
        void appendReport(final StringBuilder report) {
            report.append("## Window transition gateway\n")
                    .append("Requests: ").append(requests)
                    .append(", accepted=").append(accepted)
                    .append(", declined=").append(declined)
                    .append('\n')
                    .append("Last: ").append(operation)
                    .append(" display=").append(displayId)
                    .append(" task=").append(taskId)
                    .append('\n');
            provenance.appendReport(report);
            report.append('\n');
        }

        JSONObject toJson() throws JSONException {
            return new JSONObject()
                    .put("requests", requests)
                    .put("accepted", accepted)
                    .put("declined", declined)
                    .put("lastOperation", operation)
                    .put("lastDisplayId", displayId)
                    .put("lastTaskId", taskId)
                    .put("provenance",
                            provenance.toJson());
        }
    }
}

package io.github.mekhontsev.magicdesk;

import android.os.Parcel;
import android.os.Parcelable;
import org.json.JSONException;
import org.json.JSONObject;

/** Bounded failure evidence captured before the crashing task disappears. */
public final class DesktopProcessFailureEvent implements Parcelable {
    static final int MAX_MESSAGE_CHARS = 1_024;
    static final int MAX_STACK_CHARS = 12_000;
    final int type, pid, taskId, userId, displayId, windowingMode;
    final String processName, topActivity, reason, message, stackTrace;

    DesktopProcessFailureEvent(int type, String processName, int pid, int taskId,
            int userId, int displayId, int windowingMode, String topActivity,
            String reason, String message, String stackTrace) {
        this.type = type;
        this.processName = bounded(processName, 512);
        this.pid = pid;
        this.taskId = taskId;
        this.userId = userId;
        this.displayId = displayId;
        this.windowingMode = windowingMode;
        this.topActivity = bounded(topActivity, 1_024);
        this.reason = DesktopProcessFailure.compactReason(reason);
        this.message = bounded(message, MAX_MESSAGE_CHARS);
        this.stackTrace = bounded(stackTrace, MAX_STACK_CHARS);
    }

    String packageName() {
        return DesktopProcessFailure.packageFromProcessName(processName);
    }

    String technicalDetail(String version) {
        StringBuilder detail = new StringBuilder(DesktopProcessFailure.technicalDetail(
                processName, pid, taskId, displayId, windowingMode, topActivity, reason))
                .append(" | user=").append(userId)
                .append(" | packageVersion=").append(bounded(version, 256));
        if (!message.isEmpty()) detail.append("\n message: ").append(indent(message));
        if (!stackTrace.isEmpty()) detail.append("\n stack:\n ").append(indent(stackTrace));
        return detail.toString();
    }

    JSONObject summary() throws JSONException {
        return new JSONObject().put("process", processName).put("pid", pid)
                .put("taskId", taskId).put("userId", userId).put("displayId", displayId)
                .put("windowingMode", windowingMode).put("topActivity", topActivity)
                .put("reason", reason).put("stackCaptured", !stackTrace.isEmpty());
    }

    private static String indent(String text) { return text.replace("\n", "\n "); }

    static String bounded(String text, int limit) {
        if (limit < 0) throw new IllegalArgumentException("negative text limit");
        if (text == null) return "";
        if (text.length() <= limit && text.indexOf('\0') < 0 && text.indexOf('\r') < 0) return text;
        StringBuilder clean = new StringBuilder(Math.min(limit, text.length()));
        boolean previousCr = false;
        for (int index = 0; index < text.length(); index++) {
            char c = text.charAt(index);
            if (c == '\0') continue;
            boolean skipLf = previousCr && c == '\n';
            previousCr = c == '\r';
            if (skipLf) continue;
            clean.append(previousCr ? '\n' : c);
            if (clean.length() > limit) return BoundedText.prefix(clean, limit) + "\n[truncated]";
        }
        return clean.toString();
    }

    private DesktopProcessFailureEvent(Parcel source) {
        // The paired shell observer already captured bounded evidence, including truncation markers.
        type = source.readInt();
        processName = source.readString();
        pid = source.readInt();
        taskId = source.readInt();
        userId = source.readInt();
        displayId = source.readInt();
        windowingMode = source.readInt();
        topActivity = source.readString();
        reason = source.readString();
        message = source.readString();
        stackTrace = source.readString();
    }

    @Override public int describeContents() { return 0; }
    @Override public void writeToParcel(Parcel destination, int flags) {
        destination.writeInt(type);
        destination.writeString(processName);
        destination.writeInt(pid);
        destination.writeInt(taskId);
        destination.writeInt(userId);
        destination.writeInt(displayId);
        destination.writeInt(windowingMode);
        destination.writeString(topActivity);
        destination.writeString(reason);
        destination.writeString(message);
        destination.writeString(stackTrace);
    }

    public static final Creator<DesktopProcessFailureEvent> CREATOR = new Creator<>() {
        @Override public DesktopProcessFailureEvent createFromParcel(Parcel source) {
            return new DesktopProcessFailureEvent(source);
        }
        @Override public DesktopProcessFailureEvent[] newArray(int size) {
            return new DesktopProcessFailureEvent[size];
        }
    };
}

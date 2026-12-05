package io.github.mekhontsev.magicdesk;

import android.os.Parcel;
import android.os.Parcelable;
import java.io.IOException;

public final class ShellCommandResult implements Parcelable {
    public final int exitCode;
    public final String output;
    public final boolean truncated;

    ShellCommandResult(int exitCode, String output) { this(exitCode, output, false); }

    ShellCommandResult(int exitCode, String output, boolean truncated) {
        this.exitCode = exitCode;
        this.output = output == null ? "" : output;
        this.truncated = truncated;
    }

    String successfulOutput() throws IOException {
        if (exitCode != 0) throw new IOException("Shell command failed " + exitCode + ": " + output.trim());
        return completeOutput();
    }

    String completeOutput() throws IOException {
        if (truncated) throw new IOException("Shell command output was truncated");
        return output;
    }

    @Override public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(exitCode);
        dest.writeBoolean(truncated);
        BinderPayload.fromText(output).writeToParcel(dest, flags);
    }

    @Override public int describeContents() { return CONTENTS_FILE_DESCRIPTOR; }

    public static final Creator<ShellCommandResult> CREATOR = new Creator<>() {
        @Override public ShellCommandResult createFromParcel(Parcel source) {
            int code = source.readInt();
            boolean truncated = source.readBoolean();
            return new ShellCommandResult(code, BinderPayload.CREATOR.createFromParcel(source).text(), truncated);
        }

        @Override public ShellCommandResult[] newArray(int size) { return new ShellCommandResult[size]; }
    };
}

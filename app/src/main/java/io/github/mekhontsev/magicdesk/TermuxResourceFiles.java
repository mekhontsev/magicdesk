package io.github.mekhontsev.magicdesk;

import java.util.Arrays;
import java.util.List;

/** Termux owns these files. Reuse one authenticated shell stream for the whole lookup. */
final class TermuxResourceFiles implements ResourceFiles {
    private final ShellCommandSession session;
    TermuxResourceFiles(ShellCommandSession session) { this.session=session; }

    FreedesktopIcons icons(String home) throws Exception {
        String paths=ResourceFiles.output(session,"printf '%s\\0' \"${XDG_DATA_HOME:-$HOME/.local/share}\" \"${XDG_DATA_DIRS:-$PREFIX/share}\"",8192);
        var roots=new java.util.ArrayList<String>();
        var fields=paths.split("\u0000",-1);
        if (fields.length!=3 || !fields[2].isEmpty()) throw new java.io.IOException("Invalid Termux data roots");
        roots.add(fields[0]); roots.addAll(Arrays.asList(fields[1].split(":")));
        return new FreedesktopIcons(this,roots,home+"/.icons");
    }

    static String command(boolean directory,int limit,List<List<String>> groups) {
        String probe=directory
                ? "[ -d \"$p\" ] || continue; raw=$(find -H \"$p\" -mindepth 1 -maxdepth 1 -printf '%f\\0' | head -c "+(limit+1)+" | od -An -v -tx1 | tr -d ' \\n') || continue"
                : "[ -f \"$p\" ] || continue; raw=$(head -c "+(limit+1)+" -- \"$p\" | od -An -v -tx1 | tr -d ' \\n') || continue";
        var cmd=new StringBuilder("( export LC_ALL=C; set -o pipefail; lookup() { local p raw i=-1; for p do i=$((i+1)); ")
                .append(probe).append("; [ \"${#raw}\" -le ").append(2*limit)
                .append(" ] || continue; printf '%d:%s\\n' \"$i\" \"$raw\"; return; done; printf '%s\\n' -; }; ");
        for (var group:groups) {
            cmd.append("lookup");
            for (String path:group) cmd.append(" ").append(ShellCommandLine.quote(path));
            cmd.append("; ");
        }
        return cmd.append(") 2>/dev/null").toString();
    }
    public List<Hit> query(boolean directories,int limit,List<List<String>> groups) throws Exception {
        return ResourceFiles.parse(ResourceFiles.output(session,command(directories,limit,groups),
                groups.size()*(2*limit+16)),limit,groups);
    }
}

package io.github.mekhontsev.magicdesk;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** Read-only resource lookup in one captured filesystem. Each group returns its first match. */
interface ResourceFiles {
    record Hit(int index, byte[] data) { }
    List<Hit> query(boolean directories, int limit, List<List<String>> groups) throws Exception;

    static ResourceFiles store(String store, GuestEnvironmentLibrary.Images commands) {
        return (directories, limit, groups) -> {
            var arguments = new ArrayList<>(List.of("files", store, directories ? "list" : "read", Integer.toString(limit)));
            for (var group : groups) {
                if (arguments.size() > 4) arguments.add("--next");
                arguments.addAll(group);
            }
            return parse(commands.invoke(arguments.toArray(String[]::new)), limit, groups);
        };
    }

    static List<Hit> parse(String output, int limit, List<List<String>> groups) throws IOException {
        var lines = output.split("\n", -1);
        if (lines.length != groups.size()+1 || !lines[groups.size()].isEmpty()) throw new IOException("Incomplete file reply");
        var result = new ArrayList<Hit>();
        for (int i=0; i<groups.size(); i++) {
            String line=lines[i];
            if (line.equals("-")) { result.add(null); continue; }
            int colon=line.indexOf(':');
            if (colon<1 || colon>5 || line.length()-colon-1>limit*2) throw new IOException("Invalid file reply");
            try {
                int index=Integer.parseInt(line.substring(0,colon));
                if (index<0 || index>=groups.get(i).size()) throw new IOException("Unknown file candidate");
                result.add(new Hit(index,HexFormat.of().parseHex(line,colon+1,line.length())));
            } catch (IllegalArgumentException bad) { throw new IOException("Malformed file reply",bad); }
        }
        return result;
    }

    static String output(ShellCommandSession session,String command,int limit) throws IOException {
        var buffer=new ByteArrayOutputStream();
        var reply=session.execute(command,(bytes,offset,count)->{
            if (count>limit-buffer.size()) throw new IOException("Resource reply too large");
            buffer.write(bytes,offset,count);
        });
        if (reply.exitCode()!=0) throw new IOException("Resource query failed: "+reply.exitCode());
        return buffer.toString(StandardCharsets.UTF_8);
    }
}

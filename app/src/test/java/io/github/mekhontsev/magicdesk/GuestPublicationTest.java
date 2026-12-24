package io.github.mekhontsev.magicdesk;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class GuestPublicationTest {
    @Rule public TemporaryFolder temp=new TemporaryFolder();
    @Test public void perStoreArgumentRecordsAreDataAndIncompleteTablesFailClosed() throws Exception {
        Path home=temp.getRoot().toPath(),store=Files.createDirectories(home.resolve("a space/instances/id"));
        Path table=home.resolve(GuestLaunchSettings.DIR+store+".bindings.10501");
        String shell=Files.isExecutable(Path.of("/system/bin/sh")) ? "/system/bin/sh" : "/bin/sh";
        var cmd=new ProcessBuilder(shell,"-c","md_store=$1; shift; "+GuestLaunchSettings.arguments()+
                "printf '%s\\n' \"$@\"", "test", store.toString(),"--","/bin/test").redirectErrorStream(true);
        cmd.environment().put("HOME",home.toString());
        cmd.environment().put("MAGICDESK_COMMAND_UID","10501");
        assertEquals(List.of("--","/bin/test"),output(cmd,0));
        Files.createDirectories(table.getParent());
        String path="/mnt/android/quote ' $(false); spaces";
        Files.writeString(table,"--bind-fuse-ro\n@peer\n"+path+"\nend\n");
        assertEquals(List.of("--bind-fuse-ro","@peer",path,"--","/bin/test"),output(cmd,0));
        Files.writeString(table,"--bind-fuse-ro\n@peer\n");
        assertEquals(List.of("Android providers are unavailable"),output(cmd,1));
        Files.writeString(table,"--bind-fuse-ro\n@peer\n"+path+"\n--usb-provider\nusb-peer\nend\n");
        assertEquals(List.of("--usb-provider","usb-peer","--bind-fuse-ro","@peer",path,"--","/bin/test"),output(cmd,0));
        cmd.environment().put("MAGICDESK_COMMAND_UID","1010501");
        assertEquals(List.of("--","/bin/test"),output(cmd,0));
        cmd.environment().put("MAGICDESK_COMMAND_UID","10501");
        Files.writeString(table,"--usb-provider\nusb-peer\nend\n");
        assertEquals(List.of("--usb-provider","usb-peer","--","/bin/test"),output(cmd,0));
        for (String invalid:List.of("","--usb-provider\n","--usb-provider\n\nend\n","--usb-provider\nend\n",
                "--usb-provider\npeer\n--network\nbridge\nend\n")) {
            Files.writeString(table,invalid);
            assertEquals(List.of("Android providers are unavailable"),output(cmd,1));
        }
        Files.delete(table);
        Path network=home.resolve(GuestLaunchSettings.DIR+store+".network");
        Files.writeString(network,"bridge\n127.0.0.1:8000:80/tcp\nend\n");
        assertEquals(List.of("--magicdesk-default-publish","127.0.0.1:8000:80/tcp","--magicdesk-default-network","bridge","--","/bin/test"),output(cmd,0));
        Files.writeString(network,"none\n");
        assertEquals(List.of("Incomplete Linux network settings"),output(cmd,1));
    }
    @Test public void phoneStorageIsPerStoreAndProfileAndDoesNotReplaceTreeGrants() throws Exception {
        Path home=temp.getRoot().toPath(),store=Files.createDirectories(home.resolve("a space/instances/id"));
        String base=home.resolve(GuestLaunchSettings.DIR+store).toString();
        Files.createDirectories(Path.of(base).getParent());
        Path mode=Path.of(base+".storage.10501");
        String shell=Files.isExecutable(Path.of("/system/bin/sh")) ? "/system/bin/sh" : "/bin/sh";
        var cmd=new ProcessBuilder(shell,"-c","md_store=$1; shift; "+GuestLaunchSettings.arguments()+
                "printf '%s\\n' \"$@\"", "test", store+"/","--","argument with spaces").redirectErrorStream(true);
        cmd.environment().put("HOME",home.toString());
        cmd.environment().put("MAGICDESK_COMMAND_UID","10501");
        var guest=List.of("--","argument with spaces");
        assertEquals(guest,output(cmd,0));
        Files.writeString(mode,"READ_ONLY\n");
        assertEquals(List.of("--magicdesk-phone-storage","--bind-ro-create","/sdcard","--","argument with spaces"),
                output(cmd,0));
        cmd.environment().put("MAGICDESK_COMMAND_UID","1010501");
        assertEquals(guest,output(cmd,0));
        cmd.environment().put("MAGICDESK_COMMAND_UID","10501");
        cmd.command().set(4,store+"-other");
        assertEquals(guest,output(cmd,0));
        cmd.command().set(4,store.toString());
        Files.writeString(Path.of(base+".bindings.10501"),"--bind-fuse-ro\n@peer\n/mnt/android/tree\nend\n");
        Files.writeString(mode,"READ_WRITE\n");
        assertEquals(List.of("--magicdesk-phone-storage","--bind-create","/sdcard","--bind-fuse-ro","@peer",
                "/mnt/android/tree","--","argument with spaces"),output(cmd,0));
        for (String invalid:List.of("","READ_ONLY","READ_WRITE\nextra","READ_WRITE\n\n","BAD\n","$(false)\n")) {
            Files.writeString(mode,invalid);
            assertTrue(output(cmd,1).get(0).contains("phone storage setting"));
        }
        Files.delete(mode);
        assertEquals(List.of("--bind-fuse-ro","@peer","/mnt/android/tree","--","argument with spaces"),output(cmd,0));
    }

    private static List<String> output(ProcessBuilder cmd,int code) throws Exception {
        return FixtureCommand.output(cmd, code, 5000).lines().toList();
    }
}

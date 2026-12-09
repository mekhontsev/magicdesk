package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class FreedesktopIconsTest {
    @Rule public TemporaryFolder tmp=new TemporaryFolder();
    private static final byte[] PNG=HexFormat.of().parseHex("89504e470d0a1a0a");
    private static final byte[] SVG="<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes();
    private Path file(String name,byte[] data) throws Exception {
        var path=tmp.getRoot().toPath().resolve(name);
        Files.createDirectories(path.getParent()); return Files.write(path,data);
    }
    private ResourceFiles shell() {
        String bash=System.getenv("PREFIX")==null ? "/bin/bash" : System.getenv("PREFIX")+"/bin/bash";
        return (dirs,limit,groups)->{
            var process=new ProcessBuilder(bash,"-c",TermuxResourceFiles.command(dirs,limit,groups))
                    .directory(tmp.getRoot()).start();
            var result=BoundedProcessRunner.run(process,8000,groups.size()*(limit*2+32));
            assertEquals(result.output,0,result.exitCode);
            return ResourceFiles.parse(result.output,limit,groups);
        };
    }
    private FreedesktopIcons resolver() {
        String root=tmp.getRoot().toString();
        return new FreedesktopIcons(shell(),List.of(root+"/user",root+"/system"),root+"/legacy");
    }
    @Test public void packetsDistinguishEmptyFromMissingAndRejectTruncation() throws Exception {
        var groups=List.of(List.of("/a"),List.of("/b"));
        var records=ResourceFiles.parse("0:\n-\n",4,groups);
        assertEquals(0,records.get(0).data().length); assertNull(records.get(1));
        for (String invalid:List.of("0:\n-","1:00\n-\n","0:gg\n-\n","0:0123456789\n-\n"))
            assertThrows(IOException.class,()->ResourceFiles.parse(invalid,4,groups));
    }
    @Test public void bothLayoutsIndexAndScalableAreResolvedWithoutScanningExecutables() throws Exception {
        var gzip=new ByteArrayOutputStream();
        try(var packed=new GZIPOutputStream(gzip)) { packed.write(SVG); }
        file("system/icons/breeze/apps/48/editor.svg",SVG);
        file("system/icons/Adwaita/scalable/places/home.svgz",gzip.toByteArray());
        file("system/icons/hicolor/index.theme","[Icon Theme]\nScaledDirectories=custom@2/distributions,../escape\n".getBytes());
        file("user/icons/hicolor/custom@2/distributions/distro.svg",SVG);
        file("system/icons/breeze/preferences/32/preferences.svg",SVG);
        var result=resolver().resolve(List.of("editor.svg","home","preferences","editor.png"));
        assertArrayEquals(SVG,result.get("editor.svg"));
        assertArrayEquals(SVG,IconArtwork.svg(result.get("home"),IconArtwork.Format.SVGZ));
        assertArrayEquals(SVG,result.get("preferences")); assertFalse(result.containsKey("editor.png"));
        assertArrayEquals(SVG,resolver().logo("distro"));
    }
    @Test public void shadowingSizeBoundsAbsolutePathsAndShellQuoting() throws Exception {
        var preferred=Arrays.copyOf(PNG,9);
        file("user/icons/hicolor/96x96/apps/a.png",preferred);
        file("system/icons/hicolor/48x48/apps/a.png",PNG);
        file("system/icons/hicolor/96x96/apps/b.png",Arrays.copyOf(PNG,17000));
        file("system/icons/hicolor/64x64/apps/b.png","not an image".getBytes());
        file("system/icons/hicolor/48x48/apps/b.png",PNG);
        var absolute=file("space ' quote.svg",SVG).toString();
        var result=resolver().resolve(List.of("a","b.png",absolute,"$(touch bad)"));
        assertArrayEquals(preferred,result.get("a")); assertArrayEquals(PNG,result.get("b.png"));
        assertArrayEquals(SVG,result.get(absolute)); assertFalse(Files.exists(tmp.getRoot().toPath().resolve("bad")));
        assertNull(resolver().logo(absolute));
        assertFalse(FreedesktopIcons.valid("../icon")); assertFalse(FreedesktopIcons.valid("a\nicon"));
    }
}

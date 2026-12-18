package io.github.mekhontsev.magicdesk;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;

final class IconArtwork {
    enum Format { PNG, SVG, SVGZ }
    private static final byte[] PNG={(byte)137,80,78,71,13,10,26,10};
    private static final int MAX_XML=512*1024;

    static Format format(byte[] data) {
        if (data.length>FreedesktopIcons.MAX_BYTES) return null;
        if (data.length>=8 && Arrays.equals(data,0,8,PNG,0,8)) return Format.PNG;
        if (data.length>10 && data[0]==31 && data[1]==(byte)139 && data[2]==8) return Format.SVGZ;
        return hasSvg(data) ? Format.SVG : null;
    }
    private static boolean hasSvg(byte[] data) {
        return new String(data,0,Math.min(4096,data.length),StandardCharsets.UTF_8).contains("<svg");
    }
    static byte[] svg(byte[] bytes,Format format) throws IOException {
        if (format==Format.SVGZ) try (var gzip=new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            bytes=ByteStreams.readUpTo(gzip, MAX_XML+1);
        }
        if (bytes.length>MAX_XML || !hasSvg(bytes)) throw new IOException("Invalid SVG artwork");
        return bytes;
    }
    private IconArtwork() { }
}

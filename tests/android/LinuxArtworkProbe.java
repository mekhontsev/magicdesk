package io.github.mekhontsev.magicdesk;

import android.graphics.Bitmap;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.GZIPOutputStream;

/** Exercise the decoder from the packaged APK on Android rather than the host JVM stubs. */
public final class LinuxArtworkProbe extends android.app.Instrumentation {
    @Override public void onCreate(android.os.Bundle ignored) { start(); }
    @Override public void onStart() {
        var result=new android.os.Bundle();
        try { check(); result.putString("artwork","PASS"); finish(android.app.Activity.RESULT_OK,result); }
        catch (Throwable failure) {
            result.putString("error",android.util.Log.getStackTraceString(failure));
            finish(android.app.Activity.RESULT_CANCELED,result);
        }
    }
    private static void check() throws Exception {
        byte[] svg=("<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 8 8'>"
                +"<rect width='8' height='8' fill='#12ab34'/></svg>").getBytes(StandardCharsets.UTF_8);
        var compressed=new ByteArrayOutputStream();
        try (var gzip=new GZIPOutputStream(compressed)) { gzip.write(svg); }
        byte[] fixed=new String(svg,StandardCharsets.UTF_8).replace("viewBox='0 0 8 8'","width='8' height='8'")
                .getBytes(StandardCharsets.UTF_8);
        for (byte[] bytes:List.of(svg,compressed.toByteArray(),fixed)) {
            Bitmap rendered=ApplicationIconBitmap.decode(bytes,96);
            if (rendered==null || rendered.getWidth()!=96 || rendered.getHeight()!=96
                    || rendered.getPixel(48,48)!=0xff12ab34) throw new AssertionError("Bad "+IconArtwork.format(bytes)
                            +" pixels: "+(rendered==null ? "null" : Integer.toHexString(rendered.getPixel(48,48))));
            rendered.recycle();
        }
        // A theme-style fixture adapted from springkill's stylesheet and xlink examples.
        byte[] themed = """
                <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 12 4">
                  <style>path {fill:#222} .accent {fill:#444} #badge {fill:#555}</style>
                  <path class="accent" fill="#666" d="M0 0h4v4H0z"/>
                  <path id="badge" class="accent" d="M4 0h4v4H4z"/>
                  <defs><rect id="tile" width="4" height="4" fill="currentColor"/></defs>
                  <g color="#3daee9"><use x="8" xlink:href="#tile"/></g>
                </svg>
                """.getBytes(StandardCharsets.UTF_8);
        Bitmap themedIcon = ApplicationIconBitmap.decode(themed, 96);
        if (themedIcon == null) throw new AssertionError("Theme SVG was rejected");
        try {
            int[] colors={0xff444444,0xff555555,0xff3daee9};
            for (int i=0;i<colors.length;i++) {
                int pixel=themedIcon.getPixel(16+i*32,48);
                if (pixel!=colors[i]) throw new AssertionError("Theme sample "+i+": "+Integer.toHexString(pixel));
            }
        } finally { themedIcon.recycle(); }
        for (String input:List.of("<!DOCTYPE svg><svg/>","<svg><image/></svg>","<svg>"))
            if (ApplicationIconBitmap.decode(input.getBytes(StandardCharsets.UTF_8))!=null)
                throw new AssertionError("Invalid artwork accepted: "+input);
        System.out.println("PASS Android SVG/SVGZ pixels and rejected artwork");
    }
}

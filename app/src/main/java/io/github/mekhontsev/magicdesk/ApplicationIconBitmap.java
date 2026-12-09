package io.github.mekhontsev.magicdesk;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

/** Bounded optional artwork decoder shared by remote application catalogs. */
final class ApplicationIconBitmap {
    private static final int ICON_SIZE = 96;

    static Bitmap decode(byte[] bytes) {
        return decode(bytes,ICON_SIZE);
    }

    static Bitmap decode(byte[] bytes,int target) {
        var format=IconArtwork.format(bytes);
        if (format==null) return null;
        if (format!=IconArtwork.Format.PNG) return vector(bytes,format,target);
        final var options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (!"image/png".equals(options.outMimeType) || options.outWidth < 1 || options.outHeight < 1
                || options.outWidth > 2048 || options.outHeight > 2048) return null;
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > target * 2)
            options.inSampleSize *= 2;
        final Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (bitmap == null || Math.max(bitmap.getWidth(), bitmap.getHeight()) <= target) return bitmap;
        final float scale = (float) target / Math.max(bitmap.getWidth(), bitmap.getHeight());
        final Bitmap scaled = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * scale)),
                Math.max(1, Math.round(bitmap.getHeight() * scale)), true);
        if (scaled != bitmap) bitmap.recycle();
        return scaled;
    }
    private static Bitmap vector(byte[] bytes,IconArtwork.Format format,int size) {
        try {
            byte[] xml=IconArtwork.svg(bytes,format);
            // Theme artwork is untrusted. Do not resolve entities, nested images or external resources.
            var reader=android.util.Xml.newPullParser();
            reader.setInput(new java.io.ByteArrayInputStream(xml),null);
            int nodes=0,open=0;
            for (int event=reader.nextToken();event!=org.xmlpull.v1.XmlPullParser.END_DOCUMENT;event=reader.nextToken()) {
                if (event==org.xmlpull.v1.XmlPullParser.DOCDECL) return null;
                if (event==org.xmlpull.v1.XmlPullParser.END_TAG) { open--; continue; }
                if (event!=org.xmlpull.v1.XmlPullParser.START_TAG) continue;
                if (open++==0 && (nodes!=0 || !reader.getName().equals("svg"))) return null;
                if (++nodes>8192 || reader.getDepth()>64 || reader.getName().equals("image")) return null;
            }
            if (open!=0 || nodes==0) return null;
            var svg=com.caverock.androidsvg.SVG.getFromInputStream(new java.io.ByteArrayInputStream(xml));
            if (svg.getDocumentViewBox()==null && svg.getDocumentWidth()>0 && svg.getDocumentHeight()>0)
                svg.setDocumentViewBox(0,0,svg.getDocumentWidth(),svg.getDocumentHeight());
            svg.setDocumentWidth("100%");
            svg.setDocumentHeight("100%");
            var bitmap=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888);
            svg.renderToCanvas(new android.graphics.Canvas(bitmap),new android.graphics.RectF(0,0,size,size));
            return bitmap;
        } catch (java.io.IOException | org.xmlpull.v1.XmlPullParserException
                | com.caverock.androidsvg.SVGParseException | RuntimeException invalid) {
            android.util.Log.d("MagicDeskIcons","Cannot render vector artwork",invalid);
            return null;
        }
    }
    private ApplicationIconBitmap() { }
}

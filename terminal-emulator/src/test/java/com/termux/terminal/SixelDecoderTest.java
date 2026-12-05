package com.termux.terminal;

import org.junit.Test;
import static org.junit.Assert.*;

public final class SixelDecoderTest {
    @Test public void narrowImagesDoNotGrowAnUnrelatedAxis() throws Exception {
        for (boolean vertical : new boolean[]{false, true}) {
            var decoder = new SixelDecoder(true, 0);
            decoder.accept('#'); decoder.accept('0');
            for (int i = 0; i < (vertical ? 85 : 512); i++) {
                decoder.accept('@');
                if (vertical) decoder.accept('-');
            }
            var storage = SixelDecoder.class.getDeclaredField("pixels");
            storage.setAccessible(true);
            int capacity = ((int[])storage.get(decoder)).length;
            assertTrue("narrow raster retained " + capacity + " pixels", capacity <= 64 * 1024);
            TerminalImage image = decoder.finish(TerminalImage.JAVA_RASTER);
            assertEquals(vertical ? 1 : 512, image.width);
            assertEquals(vertical ? 510 : 6, image.height);
            for (int y = 0; y < image.height; y++) for (int x = 0; x < image.width; x++)
                assertEquals(y % 6 == 0 ? 0xff000000 : 0, image.pixelAt(x, y));
        }
    }
}

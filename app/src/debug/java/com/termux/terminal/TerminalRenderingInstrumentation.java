package com.termux.terminal;

import android.app.Activity;
import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Bundle;

import io.github.mekhontsev.magicdesk.R;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** Actual Android font/Canvas checks; no Desktop, shell service or visible Activity is needed. */
public final class TerminalRenderingInstrumentation extends Instrumentation {
    private int checks;

    @Override public void onCreate(final Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        final Bundle result = new Bundle();
        try {
            final Typeface family = getTargetContext().getResources().getFont(R.font.console_mono);
            checkFonts(family);
            for (final int width : new int[] {6, 9, 16, 23, 40}) {
                checkGeometry(width, width * 2 + 1);
            }
            checkPresentation(family);
            checkWideSelection(family);
            checkGraphics(family);
            checkRasterBackends();
            checkSmoothScroll(family);
            checks += TerminalScrollAnimationChecks.verify(family);
            io.github.mekhontsev.magicdesk.GeneratedContentInstrumentationChecks.verify(getTargetContext());
            final File atlas = new File(getTargetContext().getCacheDir(), "terminal-rendering.png");
            try (FileOutputStream output = new FileOutputStream(atlas)) {
                final Bitmap bitmap = atlas(family);
                try {
                    require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output), "atlas encoding");
                } finally {
                    bitmap.recycle();
                }
            }
            result.putString("terminal_rendering", "PASS checks=" + checks + " generatedContent=PASS atlas=" + atlas);
            finish(Activity.RESULT_OK, result);
        } catch (Exception | AssertionError error) {
            result.putString("terminal_rendering", "FAIL checks=" + checks + " " + error);
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void checkFonts(final Typeface family) {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (final float size : new float[] {8, 14, 25.5f, 45.5f, 130}) {
            final MagicDeskTerminalRenderer renderer = new MagicDeskTerminalRenderer(family, size);
            require(renderer.cellWidth() == Math.round(renderer.cellWidth()), "fractional cell width");
            require(renderer.cellHeight() == Math.round(renderer.cellHeight()), "fractional cell height");
            paint.setTextSize(size);
            float regularWidth = 0;
            for (int style = 0; style < 4; style++) {
                final Typeface face = Typeface.create(family, style);
                paint.setTypeface(face);
                require(face.getStyle() == style, "missing face " + style);
                if (style == 0) regularWidth = paint.measureText("M");
                require(Math.abs(paint.measureText("M") - regularWidth) < 0.05f, "style changed grid width");
                require(paint.measureText("M") <= renderer.cellWidth(), "text exceeds grid");
                for (final String glyph : new String[] {"A", "\u0416", "\ue0a0", "\uf013", "\uf07b", "\uf120", "\udb80\udc01"}) {
                    require(paint.hasGlyph(glyph), "missing glyph " + glyph + " style=" + style);
                }
            }
        }
    }

    private void checkGeometry(final int width, final int height) {
        final TerminalCellGeometry geometry = new TerminalCellGeometry();
        final Bitmap bitmap = Bitmap.createBitmap(width * 3, height * 3, Bitmap.Config.ARGB_8888);
        final Canvas canvas = new Canvas(bitmap);
        try {
            for (int cp = 0x2500; cp <= 0x28ff; cp++) {
                if (!TerminalCellGeometry.supports(cp)) continue;
                bitmap.eraseColor(Color.BLACK);
                require(geometry.draw(canvas, cp, width, height, width, height, Color.WHITE), "glyph declined");
                final int ink = ink(bitmap, width, height, width * 2, height * 2);
                require(cp == 0x2800 ? ink == 0 : ink > 0, "blank glyph " + Integer.toHexString(cp));
                require(ink(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight()) == ink, "glyph escaped cell");
            }
            for (final int cp : new int[] {0x2500, 0x2501, 0x2550}) {
                bitmap.eraseColor(Color.BLACK);
                for (int col = 0; col < 3; col++) geometry.draw(canvas, cp, col * width, height, width, height, Color.WHITE);
                for (int x = 1; x < width * 3; x++) {
                    for (int y = height; y < height * 2; y++) {
                        require(bitmap.getPixel(x, y) == bitmap.getPixel(0, y), "horizontal seam");
                    }
                }
            }
            for (final int cp : new int[] {0x2502, 0x2503, 0x2551}) {
                bitmap.eraseColor(Color.BLACK);
                for (int row = 0; row < 3; row++) geometry.draw(canvas, cp, width, row * height, width, height, Color.WHITE);
                for (int y = 1; y < height * 3; y++) {
                    for (int x = width; x < width * 2; x++) {
                        require(bitmap.getPixel(x, y) == bitmap.getPixel(x, 0), "vertical seam");
                    }
                }
            }
            bitmap.eraseColor(Color.BLACK);
            geometry.draw(canvas, 0x2588, width, height, width, height, Color.WHITE);
            require(ink(bitmap, width, height, width * 2, height * 2) == width * height, "full block margins");
            int previousShade = 0;
            for (int cp = 0x2591; cp <= 0x2593; cp++) {
                bitmap.eraseColor(Color.BLACK);
                geometry.draw(canvas, cp, width, height, width, height, Color.WHITE);
                final int shade = ink(bitmap, width, height, width * 2, height * 2);
                require(shade > previousShade && shade < width * height, "shade density");
                previousShade = shade;
            }
            bitmap.eraseColor(Color.BLACK);
            geometry.draw(canvas, 0x2592, width, height, width, height, Color.WHITE);
            require(bitmap.getPixel(width, height) != bitmap.getPixel(width + 1, height), "shade horizontal pattern");
            require(bitmap.getPixel(width, height) != bitmap.getPixel(width, height + 1), "shade vertical pattern");
            require(bitmap.getPixel(width, height) == bitmap.getPixel(width + 1, height + 1), "shade checkerboard");
            final int thin = Math.max(1, Math.round(width / 10.0f));
            final int cx = width + Math.round(width / 2.0f), cy = height + Math.round(height / 2.0f);
            final int railX = Math.round(cx - thin * 2 - thin / 2.0f);
            final int railY = Math.round(cy - thin * 2 - thin / 2.0f);
            bitmap.eraseColor(Color.BLACK);
            geometry.draw(canvas, 0x2554, width, height, width, height, Color.WHITE);
            require(bitmap.getPixel(railX, railY) == Color.WHITE, "double corner disconnected");
            require(bitmap.getPixel(cx, cy) == Color.BLACK, "double corner filled its gap");
            bitmap.eraseColor(Color.BLACK);
            geometry.draw(canvas, 0x256c, width, height, width, height, Color.WHITE);
            require(bitmap.getPixel(cx, cy) == Color.BLACK, "double cross filled its gap");
            for (int dot = 0; dot < 8; dot++) {
                bitmap.eraseColor(Color.BLACK);
                geometry.draw(canvas, 0x2800 | (1 << dot), width, height, width, height, Color.WHITE);
                final int col = dot == 3 || dot == 4 || dot == 5 || dot == 7 ? 1 : 0;
                final int row = dot == 6 || dot == 7 ? 3 : dot >= 3 ? dot - 3 : dot;
                final int x = width + (int) (width * (col == 0 ? 0.25f : 0.75f));
                final int y = height + (int) (height * (row + 0.5f) / 4);
                require(bitmap.getPixel(x, y) != Color.BLACK, "Braille dot position " + dot);
            }
            for (int cp = 0xe0b0; cp <= 0xe0b7; cp++) {
                bitmap.eraseColor(Color.BLACK);
                geometry.draw(canvas, cp, width, height, width, height, Color.WHITE);
                final int count = ink(bitmap, width, height, width * 2, height * 2);
                require(count > 0, "Powerline blank");
                require(count == ink(bitmap, 0, 0, width * 3, height * 3), "Powerline escaped cell");
            }
            require(!geometry.draw(canvas, 'A', 0, 0, width, height, Color.WHITE), "ordinary glyph intercepted");
        } finally {
            bitmap.recycle();
        }
    }

    private void checkPresentation(final Typeface family) {
        final MagicDeskTerminalRenderer renderer = new MagicDeskTerminalRenderer(family, 25.5f);
        final int width = (int) renderer.cellWidth(), height = (int) renderer.cellHeight();
        final TerminalEmulator emulator = emulator(8, 2, width, height);
        final Bitmap bitmap = Bitmap.createBitmap(width * 8, height * 2, Bitmap.Config.ARGB_8888);
        final Canvas canvas = new Canvas(bitmap);
        try {
            append(emulator, "\033[2J\033[H\033[31m\u2588\033[7m\u2588\033[0;8m\u2588\033[0m\ue0a0e\u0301\u754c");
            final int cursor = emulator.getCursorCol();
            renderer.draw(canvas, TerminalFrame.capture(emulator, 0, emulator.mRows), 0, 2, 0, Integer.MIN_VALUE, Integer.MIN_VALUE, 0, 0, false);
            require(bitmap.getPixel(0, 0) == emulator.mColors.mCurrentColors[1], "block foreground");
            require(bitmap.getPixel(width, 0) == Color.BLACK, "inverse block");
            require(bitmap.getPixel(width * 2, 0) == Color.BLACK, "invisible block");
            require(ink(bitmap, width * 3, 0, width * 4, height) > 0, "Nerd icon missing");
            require(ink(bitmap, width * 4, 0, width * 5, height) > 0, "combining cluster missing");
            require(ink(bitmap, width * 5, 0, width * 7, height) > 0, "wide glyph missing");
            require(cursor == 7 && emulator.getCursorCol() == cursor, "render changed logical columns");
            append(emulator, "\033[2J\033[H\033]8;;https://example.com\007\u2800\033]8;;\007");
            renderer.draw(canvas, TerminalFrame.capture(emulator, 0, emulator.mRows), 0, 2, 0, Integer.MIN_VALUE, Integer.MIN_VALUE, 0, 0, false);
            require(ink(bitmap, 0, 0, width, height) > 0, "geometric hyperlink underline missing");
            renderer.draw(canvas, TerminalFrame.capture(emulator, 0, emulator.mRows), 0, 2, 0, 0, 0, 0, 0, false);
            require(bitmap.getPixel(0, 0) != Color.BLACK, "selection missing");
        } finally {
            bitmap.recycle();
        }
    }

    private void checkWideSelection(Typeface family) {
        var renderer = new MagicDeskTerminalRenderer(family, 24);
        int cw = (int) renderer.cellWidth(), ch = (int) renderer.cellHeight();
        var terminal = emulator(4, 2, cw, ch);
        // A blank double-width glyph exposes the cursor/selection color without any text ink.
        append(terminal, "X\u3000Y\033[1;3H");
        var frame = TerminalFrame.capture(terminal, 0, 2);
        require(frame.cursorColumn == 2 && frame.cursorVisible, "cursor not in trailing cell");
        var bitmap = Bitmap.createBitmap(4 * cw, 2 * ch, Bitmap.Config.ARGB_8888);
        try {
            var canvas = new Canvas(bitmap);
            int x1 = cw + cw / 2, x2 = 2 * cw + cw / 2, y = ch / 2;
            renderer.draw(canvas, frame, 0, 2, 0, 2, 0, 2, 0, false);
            require(bitmap.getPixel(x1, y) != Color.BLACK && bitmap.getPixel(x1, y) == bitmap.getPixel(x2, y),
                    "selection of trailing cell did not cover wide glyph");
            renderer.draw(canvas, frame, 0, 2, 0, 0, Integer.MIN_VALUE, 0, 0, true);
            int cursor = frame.colors[TextStyle.COLOR_INDEX_CURSOR];
            require(bitmap.getPixel(x1, y) == cursor && bitmap.getPixel(x2, y) == cursor,
                    "cursor on trailing cell disappeared");
        } finally { bitmap.recycle(); }
    }

    private Bitmap atlas(final Typeface family) {
        final MagicDeskTerminalRenderer renderer = new MagicDeskTerminalRenderer(family, 25.5f);
        final int width = (int) renderer.cellWidth(), height = (int) renderer.cellHeight();
        final TerminalEmulator emulator = emulator(54, 32, width, height);
        final StringBuilder text = new StringBuilder("JetBrains Mono Nerd Font Mono\r\n");
        for (final String style : new String[] {"0", "1", "3", "1;3"}) {
            text.append("\033[").append(style).append("mAaZz 0123 \u041f\u0440\u0438\u0432\u0435\u0442 e\u0301 \u754c \uf013 \uf07b \uf120 \ue0a0\033[0m\r\n");
        }
        for (int row = 0; row < 8; row++) {
            for (int col = 0; col < 16; col++) text.appendCodePoint(0x2500 + row * 16 + col);
            text.append("\r\n");
        }
        text.append("\u250c\u2500\u2500\u2500\u252c\u2500\u2500\u2500\u2510  \u2554\u2550\u2550\u2550\u2566\u2550\u2550\u2550\u2557\r\n")
                .append("\u2502   \u2502   \u2502  \u2551   \u2551   \u2551\r\n")
                .append("\u2514\u2500\u2500\u2500\u2534\u2500\u2500\u2500\u2518  \u255a\u2550\u2550\u2550\u2569\u2550\u2550\u2550\u255d\r\n");
        for (int cp = 0x2580; cp <= 0x259f; cp++) text.appendCodePoint(cp);
        text.append("\r\n");
        for (int row = 0; row < 8; row++) {
            for (int col = 0; col < 32; col++) text.appendCodePoint(0x2800 + row * 32 + col);
            text.append("\r\n");
        }
        text.append("\033[44;37m shell \033[34;42m\ue0b0\033[30m termux \033[32;40m\ue0b0\033[0m\r\n");
        for (int cp = 0xe0b0; cp <= 0xe0b7; cp++) text.appendCodePoint(cp);
        append(emulator, text.toString());
        final Bitmap bitmap = Bitmap.createBitmap(width * 54, height * 32, Bitmap.Config.ARGB_8888);
        renderer.draw(new Canvas(bitmap), TerminalFrame.capture(emulator, 0, emulator.mRows), 0, 32, 0, Integer.MIN_VALUE, Integer.MIN_VALUE, 0, 0, false);
        return bitmap;
    }

    private void checkGraphics(final Typeface family) throws java.io.IOException {
        final MagicDeskTerminalRenderer renderer = new MagicDeskTerminalRenderer(family, 25.5f);
        final int cw = (int) renderer.cellWidth(), ch = (int) renderer.cellHeight();
        final TerminalEmulator terminal = emulator(30, 18, cw, ch);
        terminal.setImageFactory(AndroidTerminalImages.FACTORY);
        final Bitmap bitmap = Bitmap.createBitmap(cw * 30, ch * 18, Bitmap.Config.ARGB_8888);
        final Canvas canvas = new Canvas(bitmap);
        final String st = "\033\\";
        try {
            append(terminal, "\033_Ga=T,f=24,s=1,v=1,i=1,c=4,r=2,C=1,z=-1;/wAA" + st);
            renderer.draw(canvas, TerminalFrame.capture(terminal, 0, terminal.mRows), 0, 18, 0, -1, -1, -1, -1, false);
            require(bitmap.getPixel(cw, ch / 2) == Color.RED, "Kitty image missing");
            append(terminal, "\033[32m\u2588\033[0m");
            renderer.draw(canvas, TerminalFrame.capture(terminal, 0, terminal.mRows), 0, 18, 0, -1, -1, -1, -1, false);
            require(bitmap.getPixel(cw / 2, ch / 2) == terminal.mColors.mCurrentColors[2], "negative z text layering");
            append(terminal, "\033[H\033_Ga=T,f=32,s=1,v=1,i=2,c=4,r=2,C=1;AAD/gA==" + st);
            renderer.draw(canvas, TerminalFrame.capture(terminal, 0, terminal.mRows), 0, 18, 0, -1, -1, -1, -1, false);
            int blend = bitmap.getPixel(cw, ch / 2);
            require(Color.red(blend) >= 126 && Color.red(blend) <= 128
                    && Color.blue(blend) >= 127 && Color.blue(blend) <= 129, "RGBA alpha layering");
            append(terminal, "\033[2J");
            renderer.draw(canvas, TerminalFrame.capture(terminal, 0, terminal.mRows), 0, 18, 0, -1, -1, -1, -1, false);
            require(ink(bitmap, 0, 0, cw * 30, ch * 18) == 0, "clear screen retained images");

            Bitmap input = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888);
            input.eraseColor(Color.GREEN);
            java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
            require(input.compress(Bitmap.CompressFormat.PNG, 100, png), "PNG fixture");
            input.recycle();
            append(terminal, "\033_Ga=T,f=100,i=3,C=1;"
                    + java.util.Base64.getEncoder().encodeToString(png.toByteArray()) + st);
            renderer.draw(canvas, TerminalFrame.capture(terminal, 0, terminal.mRows), 0, 18, 0, -1, -1, -1, -1, false);
            require(bitmap.getPixel(20, 10) == Color.GREEN, "PNG decode/render");
            TerminalImage retained = terminal.getGraphics().visible(terminal.getScreen(), 0, 18).get(0).image;
            final MagicDeskTerminalRenderer attached = new MagicDeskTerminalRenderer(family, 25.5f);
            attached.draw(canvas, TerminalFrame.capture(terminal, 0, terminal.mRows), 0, 18, 0, -1, -1, -1, -1, false);
            require(retained == terminal.getGraphics().visible(terminal.getScreen(), 0, 18).get(0).image,
                    "new View replaced session raster");
            require(bitmap.getPixel(20, 10) == Color.GREEN, "new View lost image");
            append(terminal, "\033[4;1HSixel\r\n\033P0;1q#1;2;100;0;0!120~"
                    + "-#2;2;0;100;0!120~-#3;2;0;0;100!120~" + st);
            renderer.draw(canvas, TerminalFrame.capture(terminal, 0, terminal.mRows), 0, 18, 0, -1, -1, -1, -1, false);
            require(bitmap.getPixel(10, 4 * ch + 2) == Color.RED, "Sixel red band");
            require(bitmap.getPixel(10, 4 * ch + 8) == Color.GREEN, "Sixel green band");
            require(bitmap.getPixel(10, 4 * ch + 14) == Color.BLUE, "Sixel blue band");
            append(terminal, "\033[9;1H\033_Ga=T,U=1,f=24,s=1,v=1,c=2,r=1,i=42;/wAA" + st
                    + "\033[38;5;42m\udbfb\udeee\u0305\u0305\udbfb\udeee\033[0m");
            renderer.draw(canvas, TerminalFrame.capture(terminal, 0, terminal.mRows), 0, 18, 0, -1, -1, -1, -1, false);
            require(bitmap.getPixel(cw / 2, 8 * ch + ch / 2) == Color.RED, "Unicode image first cell");
            require(bitmap.getPixel(cw + cw / 2, 8 * ch + ch / 2) == Color.RED, "Unicode image inherited cell");
            append(terminal, "\033[2J\033[H\033[38;5;42m\udbfb\udeee\u0305\u0305\udbfb\udeee\033[0m");
            renderer.draw(canvas, TerminalFrame.capture(terminal, 0, terminal.mRows), 0, 18, 0, -1, -1, -1, -1, false);
            require(bitmap.getPixel(cw / 2, ch / 2) == Color.RED, "Unicode image lost on tmux redraw");
            File file = new File(getTargetContext().getCacheDir(), "terminal-graphics.png");
            try (FileOutputStream stream = new FileOutputStream(file)) {
                require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream), "graphics atlas");
            }
        } finally { bitmap.recycle(); }
    }

    private void checkSmoothScroll(final Typeface family) {
        final MagicDeskTerminalRenderer renderer = new MagicDeskTerminalRenderer(family, 25.5f);
        final int cw = (int) renderer.cellWidth(), ch = (int) renderer.cellHeight();
        final TerminalEmulator terminal = emulator(12, 6, cw, ch);
        terminal.setImageFactory(AndroidTerminalImages.FACTORY);
        append(terminal, "\033[41m row one    \033[0m\r\n"
                + "\033]8;;https://example.com\007link\033]8;;\007\r\n"
                + "\033P0;1q#1;2;100;0;0!50~-#2;2;0;100;0!50~\033\\"
                + "\033[4;1H\033_Ga=T,U=1,f=24,s=1,v=1,c=2,r=1,i=42;/wAA\033\\"
                + "\033[38;5;42m\udbfb\udeee\u0305\u0305\udbfb\udeee\033[0m"
                + "\033[2;8H\033_Ga=T,f=24,s=1,v=1,c=2,r=3,C=1;AAD/\033\\");
        final Bitmap baseline = Bitmap.createBitmap(cw * 12, ch * 4, Bitmap.Config.ARGB_8888);
        final Bitmap scrolled = Bitmap.createBitmap(cw * 12 + 4, ch * 3 + 4, Bitmap.Config.ARGB_8888);
        var pixels = new TerminalPixelComparison();
        try {
            renderer.draw(new Canvas(baseline), TerminalFrame.capture(terminal, 0, terminal.mRows), 0, 4, 0, 0, 1, 3, 1, true);
            for (final int offset : new int[] {0, 1, ch / 2, ch - 1}) {
                final Canvas canvas = new Canvas(scrolled);
                canvas.translate(2, 2);
                renderer.draw(canvas, TerminalFrame.capture(terminal, 0, terminal.mRows), 0, 3, offset, 0, 1, 3, 1, true);
                checks += pixels.compare(baseline, 0, offset, scrolled, 2, 2, cw * 12, ch * 3,
                        "fractional scroll changed text/graphics/selection offset=" + offset);
                require(ink(scrolled, 0, 0, scrolled.getWidth(), 2) == 0, "content escaped top clip");
                require(ink(scrolled, 0, ch * 3 + 2, scrolled.getWidth(), scrolled.getHeight()) == 0,
                        "content escaped bottom clip");
                require(canvas.getSaveCount() == 1, "renderer retained scroll transform");
            }
        } finally {
            baseline.recycle();
            scrolled.recycle();
        }
    }

    public static void main(String[] args) throws java.io.IOException {
        new TerminalRenderingInstrumentation().checkRasterBackends();
        System.out.println("PASS terminal raster backends");
    }

    private void checkRasterBackends() throws java.io.IOException {
        for (var factory : new TerminalImage.Factory[]{AndroidTerminalImages.FACTORY, TerminalImage.JAVA_RASTER}) {
            var terminal = emulator(4, 3, 8, 8);
            terminal.setImageFactory(factory);
            append(terminal, "\033_Ga=T,f=24,s=2,v=1,i=42,p=1,c=2,r=1,C=1;/wAAAAD/\033\\"
                    + "\033_Ga=p,i=42,p=2,U=1,c=2,r=1\033\\");
            var frame = TerminalFrame.capture(terminal, 0, 3);
            var images = new AndroidTerminalImages();
            images.retain(frame.images);
            var bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
            try {
                var canvas = new Canvas(bitmap);
                images.draw(canvas, frame.images, 2, 0, 8, 8);
                var cell = new KittyImagePlaceholder();
                cell.imageId = 42;
                cell.placementId = 2;
                for (int x = 0; x < 2; x++) {
                    cell.column = x;
                    images.drawPlaceholder(canvas, frame, cell, x, 1, 8, 8);
                }
                require(bitmap.getPixel(1, 4) == Color.RED && bitmap.getPixel(14, 4) == Color.BLUE,
                        "ordinary raster placement");
                require(bitmap.getPixel(1, 12) == Color.RED && bitmap.getPixel(14, 12) == Color.BLUE,
                        "virtual placement missing: " + factory.getClass().getName());
                var png = new java.io.ByteArrayOutputStream();
                AndroidTerminalImages.writePng(frame.images.get(0).image, png);
                byte[] bytes = png.toByteArray();
                var decoded = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                try {
                    require(decoded.getWidth() == 2 && decoded.getHeight() == 1
                            && decoded.getPixel(0, 0) == Color.RED && decoded.getPixel(1, 0) == Color.BLUE,
                            "PNG did not preserve original pixels");
                } finally { decoded.recycle(); }
            } finally { bitmap.recycle(); }
        }
    }

    private static TerminalEmulator emulator(final int columns, final int rows, final int width, final int height) {
        final TerminalOutput output = new TerminalOutput() {
            @Override public void write(final byte[] data, final int offset, final int count) { }
            @Override public void titleChanged(final String oldTitle, final String newTitle) { }
            @Override public void onCopyTextToClipboard(final String text) { }
            @Override public void onPasteTextFromClipboard() { }
            @Override public void onBell() { }
            @Override public void onColorsChanged() { }
        };
        return new TerminalEmulator(output, columns, rows, width, height, 100, null);
    }

    private static void append(final TerminalEmulator emulator, final String text) {
        final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        emulator.append(bytes, bytes.length);
    }

    private static int ink(final Bitmap bitmap, final int left, final int top, final int right, final int bottom) {
        int count = 0;
        for (int y = top; y < bottom; y++) {
            for (int x = left; x < right; x++) {
                if (bitmap.getPixel(x, y) != Color.BLACK) count++;
            }
        }
        return count;
    }

    private void require(final boolean condition, final String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
}

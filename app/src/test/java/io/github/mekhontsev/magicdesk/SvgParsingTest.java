package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.Test;

public final class SvgParsingTest {
    private static List<String> path(String data) {
        final List<String> commands = new ArrayList<>();
        SvgParsing.path(data, new SvgParsing.PathSink() {
            @Override public void moveTo(float x, float y) { commands.add("M" + f(x) + "," + f(y)); }
            @Override public void lineTo(float x, float y) { commands.add("L" + f(x) + "," + f(y)); }
            @Override public void cubicTo(float x1, float y1, float x2, float y2, float x, float y) {
                commands.add("C" + f(x1) + "," + f(y1) + " " + f(x2) + "," + f(y2) + " " + f(x) + "," + f(y));
            }
            @Override public void quadTo(float x1, float y1, float x, float y) {
                commands.add("Q" + f(x1) + "," + f(y1) + " " + f(x) + "," + f(y));
            }
            @Override public void close() { commands.add("Z"); }
        });
        return commands;
    }

    private static String f(float value) {
        final String text = String.format(Locale.ROOT, "%.2f", value + 0f);
        return text.equals("-0.00") ? "0.00" : text;
    }

    @Test public void pathDataUsesAbsoluteRelativeAndImplicitCommands() {
        assertEquals(List.of("M10.00,10.00", "L20.00,10.00", "L20.00,20.00", "L10.00,20.00", "Z", "M15.00,15.00"),
                path("M10 10 20 10 v10 h-10 z m5 5"));
        assertEquals(List.of("M1.00,2.00", "L4.00,6.00", "L4.50,6.50"), path("m1,2 3,4 .5.5"));
        assertEquals(List.of("M0.00,0.00", "L1.00,-2.00", "L1.00,-1.00"), path("M0 0l1-2 0 1"));
        assertEquals(List.of("M0.00,0.00", "L1000.00,1.00"), path("M0,0L1e3,1"));
    }

    @Test public void smoothCurvesReflectOnlyAPreviousCurveOfTheirKind() {
        assertEquals(List.of("M0.00,0.00", "C0.00,10.00 10.00,10.00 10.00,0.00", "C10.00,-10.00 20.00,-10.00 20.00,0.00"),
                path("M0 0 C0 10 10 10 10 0 S20 -10 20 0"));
        assertEquals(List.of("M0.00,0.00", "L5.00,0.00", "C5.00,0.00 9.00,4.00 10.00,0.00"), path("M0 0H5S9 4 10 0"));
        assertEquals(List.of("M0.00,0.00", "Q5.00,5.00 10.00,0.00", "Q15.00,-5.00 20.00,0.00"),
                path("M0 0Q5 5 10 0T20 0"));
    }

    @Test public void arcsEndAtTheirEndpointAndAcceptCompactFlags() {
        final List<String> arc = path("M0 0a5 5 0 1010 0");
        assertEquals("M0.00,0.00", arc.get(0));
        assertTrue(arc.size() >= 3);
        assertTrue(arc.get(arc.size() - 1).endsWith(" 10.00,0.00"));
        // A half circle from (0,0) to (10,0) with sweep 1 passes below in SVG's y-down space.
        final String first = arc.get(1);
        assertTrue(first, first.startsWith("C") && Float.parseFloat(first.substring(first.lastIndexOf(',') + 1)) > 0);
        // Zero radii draw a line; radii too small are scaled up to reach the endpoint.
        assertEquals(List.of("M0.00,0.00", "L10.00,0.00"), path("M0 0A0 5 0 0 1 10 0"));
        final List<String> scaled = path("M0 0A1 1 0 0 1 10 0");
        assertTrue(scaled.get(scaled.size() - 1).endsWith(" 10.00,0.00"));
    }

    @Test public void anErrorKeepsTheSegmentsBeforeIt() {
        assertEquals(List.of("M1.00,1.00", "L2.00,2.00"), path("M1 1L2 2L3"));
        assertEquals(List.of(), path("L1 1"));
        assertEquals(List.of("M0.00,0.00"), path("M0 0 X 4 4"));
        assertEquals(List.of(), path(null));
    }

    @Test public void transformListsComposeLeftToRight() {
        assertArrayEquals(new float[] {2, 0, 0, 2, 10, 20}, SvgParsing.transform("translate(10,20) scale(2)"), 1e-5f);
        assertArrayEquals(new float[] {2, 0, 0, 2, 20, 40}, SvgParsing.transform("scale(2) translate(10 20)"), 1e-5f);
        final float[] rotation = SvgParsing.transform("rotate(90 10 10)");
        // The centre stays fixed and (20,10) moves to (10,20).
        assertEquals(10, rotation[0] * 10 + rotation[2] * 10 + rotation[4], 1e-4);
        assertEquals(10, rotation[1] * 10 + rotation[3] * 10 + rotation[5], 1e-4);
        assertEquals(10, rotation[0] * 20 + rotation[2] * 10 + rotation[4], 1e-4);
        assertEquals(20, rotation[1] * 20 + rotation[3] * 10 + rotation[5], 1e-4);
        assertArrayEquals(new float[] {1, 2, 3, 4, 5, 6}, SvgParsing.transform("matrix(1,2,3,4,5,6)"), 0);
        assertArrayEquals(new float[] {1, 0, 1, 1, 0, 0}, SvgParsing.transform("skewX(45)"), 1e-5f);
        assertArrayEquals(new float[] {1, 0, 0, 1, 0, 0}, SvgParsing.transform(" "), 0);
        assertNull(SvgParsing.transform("translate(1,2"));
        assertNull(SvgParsing.transform("scale(1,2,3)"));
        assertNull(SvgParsing.transform("perspective(4)"));
    }

    @Test public void colorsCoverHexFunctionalAndNamedForms() {
        assertEquals(0xff112233, (int) SvgParsing.color("#123"));
        assertEquals(0x88112233, (int) SvgParsing.color("#1238"));
        assertEquals(0xff3daee9, (int) SvgParsing.color("#3DAEE9"));
        assertEquals(0x803daee9, (int) SvgParsing.color("#3daee980"));
        assertEquals(0xff3daee9, (int) SvgParsing.color("#3daee9 icc-color(sRGB, 0.2, 0.7, 0.9)"));
        assertEquals(0xff0a1400, (int) SvgParsing.color("rgb(10, 20, 0)"));
        assertEquals(0xffff8000, (int) SvgParsing.color("rgb(100%,50%,0%)"));
        assertEquals(0x80000000, (int) SvgParsing.color("rgba(0,0,0,0.5)"));
        assertEquals(0xffb0c4de, (int) SvgParsing.color("LightSteelBlue"));
        assertEquals(0, (int) SvgParsing.color("transparent"));
        assertNull(SvgParsing.color("#12"));
        assertNull(SvgParsing.color("#ggg"));
        assertNull(SvgParsing.color("url(#a)"));
        assertNull(SvgParsing.color("no-such-color"));
        assertNull(SvgParsing.color(null));
    }

    @Test public void lengthsResolveUnitsAndPercentages() {
        assertEquals(12, SvgParsing.length("12", 0, -1), 0);
        assertEquals(12, SvgParsing.length(" 12px ", 0, -1), 0);
        assertEquals(96, SvgParsing.length("1in", 0, -1), 1e-4);
        assertEquals(96, SvgParsing.length("25.4mm", 0, -1), 1e-3);
        assertEquals(16, SvgParsing.length("12pt", 0, -1), 1e-4);
        assertEquals(32, SvgParsing.length("2em", 0, -1), 0);
        assertEquals(24, SvgParsing.length("50%", 48, -1), 0);
        assertEquals(-1, SvgParsing.length("12furlongs", 0, -1), 0);
        assertEquals(-1, SvgParsing.length("px", 0, -1), 0);
        assertEquals(-1, SvgParsing.length(null, 0, -1), 0);
        assertEquals(0.25f, SvgParsing.fraction("25%"), 0);
        assertEquals(0.25f, SvgParsing.fraction(".25"), 0);
        assertArrayEquals(new float[] {0, 0, 48, 48}, SvgParsing.numbers("0 0,48 48"), 0);
        assertNull(SvgParsing.numbers("0 0 a 48"));
    }

    @Test public void styleSheetsKeepSimpleSelectorsOnly() {
        final List<SvgParsing.Rule> rules = SvgParsing.css("""
                /* Breeze */ .ColorScheme-Text { color:#232629; }
                @media (prefers-color-scheme: dark) { .ColorScheme-Text { color:#fcfcfc } }
                path.accent, #badge { fill: red !important; stroke-width: 2 }
                g > path { fill: blue }
                rect:hover { fill: green }
                """);
        assertEquals(3, rules.size());
        assertEquals(Map.of("color", "#232629"), rules.get(0).declarations());
        assertTrue(rules.get(0).matches("path", "foo ColorScheme-Text", null));
        assertTrue(!rules.get(0).matches("path", "ColorScheme-TextX", null));
        assertTrue(rules.get(1).matches("path", "accent", null));
        assertTrue(!rules.get(1).matches("rect", "accent", null));
        assertTrue(rules.get(2).matches("circle", null, "badge"));
        assertEquals("red", rules.get(2).declarations().get("fill"));
        assertEquals(11, rules.get(1).specificity());
        assertEquals(100, rules.get(2).specificity());
        assertEquals(Map.of("fill", "#fff", "opacity", "0.5"), SvgParsing.declarations("fill:#fff; ;opacity : 0.5;bad"));
    }
}

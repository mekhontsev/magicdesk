package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

import java.util.Map;

import org.junit.Test;

public final class SvgDocumentTest {
    @Test public void inkscapeDocumentsKeepSvgElementsAndXlinkReferences() {
        final SvgDocument.Element root = SvgDocument.parse("""
                \ufeff<?xml version="1.0" encoding="UTF-8"?>
                <!-- Created with Inkscape -->
                <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"
                     xmlns:sodipodi="http://sodipodi.sourceforge.net/DTD/sodipodi-0.dtd"
                     xmlns:inkscape="http://www.inkscape.org/namespaces/inkscape" viewBox="0 0 48 48">
                  <sodipodi:namedview inkscape:zoom="4"><inkscape:grid/></sodipodi:namedview>
                  <defs><linearGradient id="a"><stop offset="0"/></linearGradient>
                    <linearGradient id="b" xlink:href="#a" inkscape:collect="always"/></defs>
                  <path d="M0 0h48" style="fill:url(#b)" inkscape:label="Base"/>
                </svg>
                """);
        assertEquals("svg", root.name);
        assertEquals("0 0 48 48", root.attribute("viewBox"));
        assertEquals("{http://sodipodi.sourceforge.net/DTD/sodipodi-0.dtd}namedview", root.children.get(0).name);
        final SvgDocument.Element reference = root.children.get(1).children.get(1);
        assertEquals("#a", reference.href());
        assertNull(reference.attribute("inkscape:collect"));
        assertEquals(Map.of("d", "M0 0h48", "style", "fill:url(#b)"), root.children.get(2).attributes);
    }

    @Test public void prefixedSvgAndPlainHrefAreRecognised() {
        final SvgDocument.Element root = SvgDocument.parse(
                "<svg:svg xmlns:svg='http://www.w3.org/2000/svg'><svg:use href='#x' xlink:href='#y'/></svg:svg>");
        assertEquals("svg", root.name);
        assertEquals("use", root.children.get(0).name);
        // An undeclared prefix is not XLink.
        assertEquals("#x", root.children.get(0).href());
        final SvgDocument.Element unnamespaced = SvgDocument.parse("<svg><rect/></svg>");
        assertEquals("rect", unnamespaced.children.get(0).name);
        final SvgDocument.Element foreign = SvgDocument.parse("<svg xmlns='urn:other'/>");
        assertEquals("{urn:other}svg", foreign.name);
    }

    @Test public void styleTextAndReferencesAreDecoded() {
        final SvgDocument.Element root = SvgDocument.parse("""
                <!DOCTYPE svg PUBLIC "-//W3C//DTD SVG 1.1//EN" "http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd" [
                  <!ENTITY ns_svg "http://www.w3.org/2000/svg">
                  <!ENTITY color "#3daee9">
                  <!ENTITY % parameter "ignored">
                ]>
                <svg xmlns="&ns_svg;"><style type="text/css"><![CDATA[ .a { fill: &color; } ]]> path { fill: &color; }</style>
                <title>A &amp; B &#x263a; &#65;</title><path id="&quot;q&apos;" fill="&color;"/></svg>
                """);
        assertEquals("svg", root.name);
        assertEquals(" .a { fill: &color; }  path { fill: #3daee9 }", root.children.get(0).text.toString());
        assertEquals("\"q'", root.children.get(2).attribute("id"));
        assertEquals("#3daee9", root.children.get(2).attribute("fill"));
    }

    @Test public void entitiesCannotExpandIntoReferencesOrMarkup() {
        assertThrows(IllegalArgumentException.class, () -> SvgDocument.parse(
                "<!DOCTYPE svg [<!ENTITY a \"xx\"><!ENTITY b \"&a;&a;\">]><svg fill='&b;'/>"));
        assertThrows(IllegalArgumentException.class, () -> SvgDocument.parse(
                "<!DOCTYPE svg [<!ENTITY a \"<g/>\">]><svg>&a;</svg>"));
        assertThrows(IllegalArgumentException.class, () -> SvgDocument.parse(
                "<!DOCTYPE svg [<!ENTITY a SYSTEM \"file:///etc/passwd\">]><svg fill='&a;'/>"));
        assertThrows(IllegalArgumentException.class, () -> SvgDocument.parse(
                "<!DOCTYPE svg [<!ENTITY a \"" + "x".repeat(257) + "\">]><svg fill='&a;'/>"));
        assertThrows(IllegalArgumentException.class, () -> SvgDocument.parse("<svg fill='&undefined;'/>"));
    }

    @Test public void malformedAndOversizedDocumentsAreRejected() {
        for (String text : new String[] {"", "text", "<svg>", "<svg></g>", "<svg/><svg/>", "<svg a=b/>",
                "<svg a='1'", "<svg><!-- open</svg>", "<svg/>trailing", "<svg><![CDATA[x</svg>"}) {
            assertThrows(text, IllegalArgumentException.class, () -> SvgDocument.parse(text));
        }
        assertEquals("svg", SvgDocument.parse("<svg/> <!-- after -->\n").name);
        final String deep = "<g>".repeat(SvgDocument.MAX_DEPTH) + "</g>".repeat(SvgDocument.MAX_DEPTH);
        assertThrows(IllegalArgumentException.class, () -> SvgDocument.parse("<svg>" + deep + "</svg>"));
        final String many = "<g/>".repeat(SvgDocument.MAX_ELEMENTS);
        assertThrows(IllegalArgumentException.class, () -> SvgDocument.parse("<svg>" + many + "</svg>"));
    }
}

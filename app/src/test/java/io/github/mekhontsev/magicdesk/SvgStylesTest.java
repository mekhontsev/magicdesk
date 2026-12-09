package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.Map;

import org.junit.Test;

public final class SvgStylesTest {
    private static final SvgDocument.Element ROOT = SvgDocument.parse("""
            <svg xmlns="http://www.w3.org/2000/svg" fill="#111">
              <style>
                .ColorScheme-Text { color: #232629 }
                path { fill: #222; stroke: #333 }
                .accent { fill: #444 }
                #badge { fill: #555 }
              </style>
              <style type="text/x-other">path { fill: #999 }</style>
              <g stroke-width="3" opacity="0.5" class="ColorScheme-Text">
                <path id="plain"/>
                <path id="presentation" fill="#666"/>
                <path id="accent" class="accent" fill="#666"/>
                <path id="badge" class="accent" style="stroke:#777"/>
                <path id="inline" class="accent" style="fill:#888; stroke-width: inherit"/>
                <rect id="current" style="fill:currentColor;color:#3daee9"/>
                <rect id="inheriting" style="opacity:inherit"/>
              </g>
            </svg>
            """);

    private static SvgDocument.Element byId(String id) {
        return find(ROOT, id);
    }

    private static SvgDocument.Element find(SvgDocument.Element element, String id) {
        if (id.equals(element.attribute("id"))) return element;
        for (SvgDocument.Element child : element.children) {
            final SvgDocument.Element found = find(child, id);
            if (found != null) return found;
        }
        return null;
    }

    private static Map<String, String> computed(String id) {
        final SvgStyles styles = new SvgStyles(ROOT);
        final Map<String, String> root = styles.computed(ROOT, Map.of());
        final SvgDocument.Element group = ROOT.children.get(2);
        return styles.computed(byId(id), styles.computed(group, root));
    }

    @Test public void styleSheetRulesOverridePresentationAttributesByOrderAndSpecificity() {
        assertEquals("#222", computed("plain").get("fill"));
        assertEquals("#222", computed("presentation").get("fill"));
        assertEquals("#444", computed("accent").get("fill"));
        assertEquals("#555", computed("badge").get("fill"));
        assertEquals("#777", computed("badge").get("stroke"));
        assertEquals("#888", computed("inline").get("fill"));
    }

    @Test public void inheritedPropertiesFlowAndLocalOnesDoNot() {
        final Map<String, String> plain = computed("plain");
        assertEquals("3", plain.get("stroke-width"));
        assertEquals("#232629", plain.get("color"));
        assertNull(plain.get("opacity"));
        assertEquals("3", computed("inline").get("stroke-width"));
        assertEquals("0.5", computed("inheriting").get("opacity"));
        final Map<String, String> current = computed("current");
        assertEquals("currentColor", current.get("fill"));
        assertEquals("#3daee9", current.get("color"));
        // No rule styles a rect, so it inherits the root's presentation attribute.
        assertEquals("#111", computed("inheriting").get("fill"));
    }
}

package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Computed presentation properties of SVG elements.
 *
 * <p>Presentation attributes yield to style sheet rules, ordered by specificity and then document
 * order, and a {@code style} attribute overrides both. Inherited properties take the parent's
 * computed value unless specified; {@code inherit} does so explicitly. {@code currentColor} stays a
 * keyword here and is resolved against the using element's computed {@code color}.
 */
final class SvgStyles {
    static final Set<String> INHERITED = Set.of("fill", "fill-opacity", "fill-rule", "stroke", "stroke-width",
            "stroke-opacity", "stroke-linecap", "stroke-linejoin", "stroke-miterlimit", "stroke-dasharray",
            "stroke-dashoffset", "color", "visibility", "clip-rule");
    private static final Set<String> LOCAL = Set.of("opacity", "display", "clip-path", "mask", "filter",
            "stop-color", "stop-opacity");

    private final List<SvgParsing.Rule> rules = new ArrayList<>();

    SvgStyles(SvgDocument.Element root) {
        collect(root);
        // A stable sort keeps document order within one specificity.
        rules.sort(Comparator.comparingInt(SvgParsing.Rule::specificity));
    }

    private void collect(SvgDocument.Element element) {
        if (element.name.equals("style")) {
            final String type = element.attribute("type");
            if (type == null || type.isBlank() || type.trim().equalsIgnoreCase("text/css")) {
                rules.addAll(SvgParsing.css(element.text.toString()));
            }
        }
        for (SvgDocument.Element child : element.children) collect(child);
    }

    /** Values specified on the element itself, before inheritance. */
    Map<String, String> specified(SvgDocument.Element element) {
        final Map<String, String> result = new HashMap<>();
        for (Map.Entry<String, String> attribute : element.attributes.entrySet()) {
            if (known(attribute.getKey())) result.put(attribute.getKey(), attribute.getValue().trim());
        }
        final String classes = element.attribute("class");
        final String id = element.attribute("id");
        for (SvgParsing.Rule rule : rules) {
            if (rule.matches(element.name, classes, id)) put(result, rule.declarations());
        }
        put(result, SvgParsing.declarations(element.attribute("style")));
        return result;
    }

    /** Computed values from the parent's computed values. */
    Map<String, String> computed(SvgDocument.Element element, Map<String, String> parent) {
        final Map<String, String> result = new HashMap<>();
        for (String property : INHERITED) {
            final String value = parent.get(property);
            if (value != null) result.put(property, value);
        }
        for (Map.Entry<String, String> entry : specified(element).entrySet()) {
            if (entry.getValue().equalsIgnoreCase("inherit")) {
                final String value = parent.get(entry.getKey());
                if (value == null) result.remove(entry.getKey());
                else result.put(entry.getKey(), value);
            } else {
                result.put(entry.getKey(), entry.getValue());
            }
        }
        return result;
    }

    private static void put(Map<String, String> target, Map<String, String> declarations) {
        for (Map.Entry<String, String> entry : declarations.entrySet()) {
            if (known(entry.getKey()) && !entry.getValue().isEmpty()) target.put(entry.getKey(), entry.getValue());
        }
    }

    private static boolean known(String property) {
        return INHERITED.contains(property) || LOCAL.contains(property);
    }
}

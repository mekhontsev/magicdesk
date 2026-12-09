package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded XML reader for SVG artwork: elements, attributes and style text.
 *
 * <p>Elements in the SVG namespace (or in no namespace) keep their local name; others keep a
 * qualified name that no renderer recognises. XLink attributes are named {@code xlink:NAME};
 * other namespaced attributes are dropped. Internal entities are accepted only as short literal
 * text, so a reference cannot expand into markup or further references.
 */
final class SvgDocument {
    static final int MAX_DEPTH = 64;
    static final int MAX_ELEMENTS = 20_000;
    private static final int MAX_ENTITY = 256;
    private static final String SVG = "http://www.w3.org/2000/svg";
    private static final String XLINK = "http://www.w3.org/1999/xlink";

    static final class Element {
        final String name;
        final Map<String, String> attributes;
        final List<Element> children = new ArrayList<>();
        final StringBuilder text = new StringBuilder();
        private final Map<String, String> namespaces;

        private Element(String name, Map<String, String> attributes, Map<String, String> namespaces) {
            this.name = name;
            this.attributes = attributes;
            this.namespaces = namespaces;
        }

        String attribute(String key) {
            return attributes.get(key);
        }

        /** SVG 2 {@code href}, falling back to SVG 1.1 {@code xlink:href}. */
        String href() {
            final String value = attributes.get("href");
            return value != null ? value : attributes.get("xlink:href");
        }
    }

    private final String text;
    private final Map<String, String> entities = new HashMap<>();
    private int at, elements;

    private SvgDocument(String text) {
        this.text = text;
    }

    /** The root element; malformed or oversized documents throw {@link IllegalArgumentException}. */
    static Element parse(String text) {
        return new SvgDocument(text).document();
    }

    private Element document() {
        if (text.startsWith("\ufeff")) at = 1;
        final List<Element> open = new ArrayList<>();
        final List<String> tags = new ArrayList<>();
        Element root = null;
        while (at < text.length()) {
            final int tag = text.indexOf('<', at);
            final Element current = open.isEmpty() ? null : open.get(open.size() - 1);
            if (tag != at) {
                final int end = tag < 0 ? text.length() : tag;
                characters(current, text.substring(at, end), true);
                at = end;
                continue;
            }
            if (text.startsWith("<!--", at)) {
                at = after("-->", at + 4);
            } else if (text.startsWith("<![CDATA[", at)) {
                final int end = text.indexOf("]]>", at + 9);
                if (end < 0 || current == null) throw error("unterminated character data");
                characters(current, text.substring(at + 9, end), false);
                at = end + 3;
            } else if (text.startsWith("<!DOCTYPE", at)) {
                if (root != null) throw error("misplaced document type");
                doctype();
            } else if (text.startsWith("<?", at)) {
                at = after("?>", at + 2);
            } else if (text.startsWith("</", at)) {
                final int end = text.indexOf('>', at);
                if (end < 0 || current == null) throw error("unexpected end tag");
                final String name = text.substring(at + 2, end).trim();
                if (!name.equals(tags.remove(tags.size() - 1))) throw error("mismatched end tag");
                open.remove(open.size() - 1);
                at = end + 1;
            } else {
                if (root != null && open.isEmpty()) throw error("content after the root element");
                final String[] openTag = new String[1];
                final Element element = start(current, openTag);
                if (root == null) root = element;
                else current.children.add(element);
                if (openTag[0] != null) {
                    open.add(element);
                    tags.add(openTag[0]);
                    if (open.size() > MAX_DEPTH) throw error("nesting too deep");
                }
            }
        }
        if (root == null || !open.isEmpty()) throw error("incomplete document");
        return root;
    }

    private void characters(Element current, String value, boolean decode) {
        if (current == null) {
            if (!value.isBlank()) throw error("text outside the root element");
            return;
        }
        // Only style sheets consume text; other character data is decoded for validation only.
        final String decoded = decode ? decode(value) : value;
        if (current.name.equals("style")) current.text.append(decoded);
    }

    /** Reads a start tag; {@code open[0]} receives its name unless the element is empty. */
    private Element start(Element parent, String[] open) {
        at++;
        final String tag = name();
        if (tag.isEmpty()) throw error("missing element name");
        final Map<String, String> raw = new LinkedHashMap<>();
        while (true) {
            skipSpace();
            if (at >= text.length()) throw error("unterminated tag");
            if (text.startsWith("/>", at)) {
                at += 2;
                break;
            }
            if (text.charAt(at) == '>') {
                open[0] = tag;
                at++;
                break;
            }
            final String key = name();
            if (key.isEmpty()) throw error("invalid attribute");
            skipSpace();
            if (at >= text.length() || text.charAt(at) != '=') throw error("attribute without value");
            at++;
            skipSpace();
            if (at >= text.length() || (text.charAt(at) != '"' && text.charAt(at) != '\'')) {
                throw error("unquoted attribute");
            }
            final char quote = text.charAt(at);
            final int end = text.indexOf(quote, at + 1);
            if (end < 0) throw error("unterminated attribute");
            raw.putIfAbsent(key, decode(text.substring(at + 1, end)));
            at = end + 1;
        }
        if (++elements > MAX_ELEMENTS) throw error("too many elements");
        final Map<String, String> namespaces = new HashMap<>(parent == null ? Map.of() : parent.namespaces);
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            if (entry.getKey().equals("xmlns")) namespaces.put("", entry.getValue());
            else if (entry.getKey().startsWith("xmlns:")) namespaces.put(entry.getKey().substring(6), entry.getValue());
        }
        final Map<String, String> attributes = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            final String key = entry.getKey();
            final int colon = key.indexOf(':');
            if (colon < 0) {
                if (!key.equals("xmlns")) attributes.put(key, entry.getValue());
            } else if (XLINK.equals(namespaces.get(key.substring(0, colon)))) {
                attributes.put("xlink:" + key.substring(colon + 1), entry.getValue());
            }
        }
        final int colon = tag.indexOf(':');
        final String uri = namespaces.get(colon < 0 ? "" : tag.substring(0, colon));
        final String local = colon < 0 ? tag : tag.substring(colon + 1);
        final String name = uri == null && colon < 0 || SVG.equals(uri) ? local : "{" + uri + "}" + local;
        return new Element(name, attributes, namespaces);
    }

    /** Records short literal internal entities and skips the rest of the document type. */
    private void doctype() {
        at += 9;
        while (at < text.length()) {
            final char c = text.charAt(at);
            if (c == '>') {
                at++;
                return;
            }
            if (c == '"' || c == '\'') {
                at = after(String.valueOf(c), at + 1);
            } else if (c == '[') {
                at++;
                subset();
            } else {
                at++;
            }
        }
        throw error("unterminated document type");
    }

    private void subset() {
        while (at < text.length()) {
            if (text.charAt(at) == ']') {
                at++;
                return;
            }
            if (text.startsWith("<!--", at)) {
                at = after("-->", at + 4);
            } else if (text.startsWith("<!ENTITY", at)) {
                at += 8;
                skipSpace();
                final boolean parameter = at < text.length() && text.charAt(at) == '%';
                if (parameter) {
                    at++;
                    skipSpace();
                }
                final String name = name();
                skipSpace();
                if (at >= text.length()) throw error("unterminated entity");
                final char quote = text.charAt(at);
                if (quote != '"' && quote != '\'') {
                    // An external entity is never loaded; a reference to it fails.
                    at = after(">", at);
                    continue;
                }
                final int end = text.indexOf(quote, at + 1);
                if (end < 0) throw error("unterminated entity");
                final String value = text.substring(at + 1, end);
                at = after(">", end + 1);
                if (!parameter && !name.isEmpty() && value.length() <= MAX_ENTITY
                        && value.indexOf('&') < 0 && value.indexOf('<') < 0 && value.indexOf('%') < 0) {
                    entities.putIfAbsent(name, value);
                }
            } else if (text.startsWith("<!", at) || text.startsWith("<?", at)) {
                at = after(">", at + 2);
            } else {
                at++;
            }
        }
        throw error("unterminated document type");
    }

    private String decode(String value) {
        if (value.indexOf('&') < 0) return value;
        final StringBuilder result = new StringBuilder(value.length());
        int index = 0;
        while (index < value.length()) {
            final char c = value.charAt(index);
            if (c != '&') {
                result.append(c);
                index++;
                continue;
            }
            final int end = value.indexOf(';', index);
            if (end < 0) throw error("unterminated reference");
            final String name = value.substring(index + 1, end);
            if (name.startsWith("#")) {
                try {
                    final int code = name.startsWith("#x") ? Integer.parseInt(name.substring(2), 16)
                            : Integer.parseInt(name.substring(1));
                    if (!Character.isValidCodePoint(code)) throw error("invalid character reference");
                    result.appendCodePoint(code);
                } catch (NumberFormatException failure) {
                    throw error("invalid character reference");
                }
            } else {
                final String replacement = switch (name) {
                    case "lt" -> "<";
                    case "gt" -> ">";
                    case "amp" -> "&";
                    case "quot" -> "\"";
                    case "apos" -> "'";
                    default -> entities.get(name);
                };
                if (replacement == null) throw error("undefined entity");
                result.append(replacement);
            }
            index = end + 1;
        }
        return result.toString();
    }

    private String name() {
        final int start = at;
        while (at < text.length()) {
            final char c = text.charAt(at);
            if (Character.isWhitespace(c) || c == '=' || c == '>' || c == '/' || c == '<' || c == '"'
                    || c == '\'' || c == '[' || c == ']') break;
            at++;
        }
        return text.substring(start, at);
    }

    private void skipSpace() {
        while (at < text.length() && Character.isWhitespace(text.charAt(at))) at++;
    }

    private int after(String terminator, int from) {
        final int end = text.indexOf(terminator, from);
        if (end < 0) throw error("unterminated markup");
        return end + terminator.length();
    }

    private static IllegalArgumentException error(String message) {
        return new IllegalArgumentException("Invalid SVG: " + message);
    }
}

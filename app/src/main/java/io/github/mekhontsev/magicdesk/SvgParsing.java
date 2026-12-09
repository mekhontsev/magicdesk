package io.github.mekhontsev.magicdesk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Pure parsers for the static SVG subset used by Linux icon themes; {@link SvgIcon} renders. */
final class SvgParsing {
    interface PathSink {
        void moveTo(float x, float y);
        void lineTo(float x, float y);
        void cubicTo(float x1, float y1, float x2, float y2, float x, float y);
        void quadTo(float x1, float y1, float x, float y);
        void close();
    }

    /** A simple CSS rule: one compound selector of a type, a class and/or an ID. */
    record Rule(String type, String className, String id, Map<String, String> declarations) {
        int specificity() { return (id != null ? 100 : 0) + (className != null ? 10 : 0) + (type != null ? 1 : 0); }

        boolean matches(String elementType, String classes, String elementId) {
            if (type != null && !type.equals(elementType)) return false;
            if (id != null && !id.equals(elementId)) return false;
            if (className == null) return true;
            if (classes == null) return false;
            for (String value : classes.trim().split("\\s+")) if (value.equals(className)) return true;
            return false;
        }
    }

    private SvgParsing() { }

    /**
     * Reads path data. As SVG specifies, an error ends the path after the last complete segment.
     */
    static void path(String data, PathSink sink) {
        final Numbers in = new Numbers(data == null ? "" : data);
        char command = 0, previous = 0;
        float x = 0, y = 0, startX = 0, startY = 0, controlX = 0, controlY = 0;
        while (true) {
            in.skipSeparators();
            if (in.end()) return;
            final char next = in.peek();
            if (isCommand(next)) {
                // Path data must begin with a move.
                if (previous == 0 && next != 'M' && next != 'm') return;
                command = next;
                in.advance();
            } else if (command == 0 || !in.startsNumber()) {
                return;
            }
            final boolean relative = Character.isLowerCase(command);
            final float baseX = relative ? x : 0, baseY = relative ? y : 0;
            switch (Character.toUpperCase(command)) {
                case 'Z' -> {
                    sink.close();
                    x = startX;
                    y = startY;
                    previous = 'Z';
                    command = 0;
                    continue;
                }
                case 'M' -> {
                    final float nx = in.number() + baseX, ny = in.number() + baseY;
                    if (in.failed()) return;
                    sink.moveTo(nx, ny);
                    x = startX = nx;
                    y = startY = ny;
                    command = relative ? 'l' : 'L';
                }
                case 'L' -> {
                    final float nx = in.number() + baseX, ny = in.number() + baseY;
                    if (in.failed()) return;
                    sink.lineTo(nx, ny);
                    x = nx;
                    y = ny;
                }
                case 'H' -> {
                    final float nx = in.number() + baseX;
                    if (in.failed()) return;
                    sink.lineTo(nx, y);
                    x = nx;
                }
                case 'V' -> {
                    final float ny = in.number() + baseY;
                    if (in.failed()) return;
                    sink.lineTo(x, ny);
                    y = ny;
                }
                case 'C' -> {
                    final float x1 = in.number() + baseX, y1 = in.number() + baseY;
                    final float x2 = in.number() + baseX, y2 = in.number() + baseY;
                    final float nx = in.number() + baseX, ny = in.number() + baseY;
                    if (in.failed()) return;
                    sink.cubicTo(x1, y1, x2, y2, nx, ny);
                    controlX = x2;
                    controlY = y2;
                    x = nx;
                    y = ny;
                }
                case 'S' -> {
                    final boolean smooth = previous == 'C' || previous == 'S';
                    final float x1 = smooth ? 2 * x - controlX : x, y1 = smooth ? 2 * y - controlY : y;
                    final float x2 = in.number() + baseX, y2 = in.number() + baseY;
                    final float nx = in.number() + baseX, ny = in.number() + baseY;
                    if (in.failed()) return;
                    sink.cubicTo(x1, y1, x2, y2, nx, ny);
                    controlX = x2;
                    controlY = y2;
                    x = nx;
                    y = ny;
                }
                case 'Q' -> {
                    final float x1 = in.number() + baseX, y1 = in.number() + baseY;
                    final float nx = in.number() + baseX, ny = in.number() + baseY;
                    if (in.failed()) return;
                    sink.quadTo(x1, y1, nx, ny);
                    controlX = x1;
                    controlY = y1;
                    x = nx;
                    y = ny;
                }
                case 'T' -> {
                    final boolean smooth = previous == 'Q' || previous == 'T';
                    final float x1 = smooth ? 2 * x - controlX : x, y1 = smooth ? 2 * y - controlY : y;
                    final float nx = in.number() + baseX, ny = in.number() + baseY;
                    if (in.failed()) return;
                    sink.quadTo(x1, y1, nx, ny);
                    controlX = x1;
                    controlY = y1;
                    x = nx;
                    y = ny;
                }
                case 'A' -> {
                    final float rx = in.number(), ry = in.number(), rotation = in.number();
                    final int large = in.flag(), sweep = in.flag();
                    final float nx = in.number() + baseX, ny = in.number() + baseY;
                    if (in.failed() || large < 0 || sweep < 0) return;
                    arc(sink, x, y, rx, ry, rotation, large == 1, sweep == 1, nx, ny);
                    x = nx;
                    y = ny;
                }
                default -> {
                    return;
                }
            }
            previous = Character.toUpperCase(command);
        }
    }

    /** SVG elliptical arc, converted to at most four cubic segments (SVG 1.1 appendix F.6). */
    static void arc(PathSink sink, float x0, float y0, float rxIn, float ryIn, float degrees,
            boolean largeArc, boolean sweep, float x, float y) {
        if (x0 == x && y0 == y) return;
        double rx = Math.abs(rxIn), ry = Math.abs(ryIn);
        if (rx == 0 || ry == 0) {
            sink.lineTo(x, y);
            return;
        }
        final double phi = Math.toRadians(degrees % 360);
        final double cos = Math.cos(phi), sin = Math.sin(phi);
        final double dx = (x0 - x) / 2.0, dy = (y0 - y) / 2.0;
        final double x1 = cos * dx + sin * dy, y1 = -sin * dx + cos * dy;
        final double lambda = x1 * x1 / (rx * rx) + y1 * y1 / (ry * ry);
        if (lambda > 1) {
            rx *= Math.sqrt(lambda);
            ry *= Math.sqrt(lambda);
        }
        final double numerator = rx * rx * ry * ry - rx * rx * y1 * y1 - ry * ry * x1 * x1;
        final double denominator = rx * rx * y1 * y1 + ry * ry * x1 * x1;
        double coefficient = denominator == 0 ? 0 : Math.sqrt(Math.max(0, numerator / denominator));
        if (largeArc == sweep) coefficient = -coefficient;
        final double cx1 = coefficient * rx * y1 / ry, cy1 = -coefficient * ry * x1 / rx;
        final double cx = cos * cx1 - sin * cy1 + (x0 + x) / 2.0;
        final double cy = sin * cx1 + cos * cy1 + (y0 + y) / 2.0;
        final double ux = (x1 - cx1) / rx, uy = (y1 - cy1) / ry;
        final double vx = (-x1 - cx1) / rx, vy = (-y1 - cy1) / ry;
        final double start = Math.atan2(uy, ux);
        double extent = Math.atan2(ux * vy - uy * vx, ux * vx + uy * vy);
        if (!sweep && extent > 0) extent -= 2 * Math.PI;
        else if (sweep && extent < 0) extent += 2 * Math.PI;
        final int segments = Math.max(1, (int) Math.ceil(Math.abs(extent) / (Math.PI / 2) - 1e-7));
        final double delta = extent / segments;
        final double t = 4.0 / 3.0 * Math.tan(delta / 4);
        double angle = start;
        for (int index = 0; index < segments; index++) {
            final double a = angle, b = angle + delta;
            final double c1x = Math.cos(a) - t * Math.sin(a), c1y = Math.sin(a) + t * Math.cos(a);
            final double c2x = Math.cos(b) + t * Math.sin(b), c2y = Math.sin(b) - t * Math.cos(b);
            final boolean last = index == segments - 1;
            final double ex = Math.cos(b), ey = Math.sin(b);
            sink.cubicTo(
                    (float) (cx + rx * c1x * cos - ry * c1y * sin), (float) (cy + rx * c1x * sin + ry * c1y * cos),
                    (float) (cx + rx * c2x * cos - ry * c2y * sin), (float) (cy + rx * c2x * sin + ry * c2y * cos),
                    last ? x : (float) (cx + rx * ex * cos - ry * ey * sin),
                    last ? y : (float) (cy + rx * ex * sin + ry * ey * cos));
            angle = b;
        }
    }

    /**
     * An affine transform list as {a, b, c, d, e, f}: x' = a x + c y + e, y' = b x + d y + f.
     * An invalid list yields null; SVG then ignores the attribute.
     */
    static float[] transform(String value) {
        float[] result = {1, 0, 0, 1, 0, 0};
        if (value == null) return result;
        final String text = value.trim();
        int at = 0;
        while (at < text.length()) {
            while (at < text.length() && (Character.isWhitespace(text.charAt(at)) || text.charAt(at) == ',')) at++;
            if (at >= text.length()) break;
            final int open = text.indexOf('(', at), close = open < 0 ? -1 : text.indexOf(')', open);
            if (open < 0 || close < 0) return null;
            final String name = text.substring(at, open).trim();
            final Numbers in = new Numbers(text.substring(open + 1, close));
            final List<Float> args = new ArrayList<>();
            while (true) {
                in.skipSeparators();
                if (in.end()) break;
                final float number = in.number();
                if (in.failed()) return null;
                args.add(number);
            }
            final float[] next = function(name, args);
            if (next == null) return null;
            result = multiply(result, next);
            at = close + 1;
        }
        return result;
    }

    private static float[] function(String name, List<Float> args) {
        final int n = args.size();
        switch (name) {
            case "matrix":
                return n == 6 ? new float[] {args.get(0), args.get(1), args.get(2), args.get(3), args.get(4), args.get(5)}
                        : null;
            case "translate":
                return n == 1 || n == 2 ? new float[] {1, 0, 0, 1, args.get(0), n == 2 ? args.get(1) : 0} : null;
            case "scale":
                return n == 1 || n == 2 ? new float[] {args.get(0), 0, 0, n == 2 ? args.get(1) : args.get(0), 0, 0}
                        : null;
            case "rotate": {
                if (n != 1 && n != 3) return null;
                final double radians = Math.toRadians(args.get(0));
                final float cos = (float) Math.cos(radians), sin = (float) Math.sin(radians);
                final float[] rotation = {cos, sin, -sin, cos, 0, 0};
                if (n == 1) return rotation;
                final float cx = args.get(1), cy = args.get(2);
                return multiply(multiply(new float[] {1, 0, 0, 1, cx, cy}, rotation), new float[] {1, 0, 0, 1, -cx, -cy});
            }
            case "skewX":
                return n == 1 ? new float[] {1, 0, (float) Math.tan(Math.toRadians(args.get(0))), 1, 0, 0} : null;
            case "skewY":
                return n == 1 ? new float[] {1, (float) Math.tan(Math.toRadians(args.get(0))), 0, 1, 0, 0} : null;
            default:
                return null;
        }
    }

    static float[] multiply(float[] m, float[] n) {
        return new float[] {
                m[0] * n[0] + m[2] * n[1], m[1] * n[0] + m[3] * n[1],
                m[0] * n[2] + m[2] * n[3], m[1] * n[2] + m[3] * n[3],
                m[0] * n[4] + m[2] * n[5] + m[4], m[1] * n[4] + m[3] * n[5] + m[5]};
    }

    /** An opaque or translucent color as ARGB, or null for none, paint servers and unknown names. */
    static Integer color(String value) {
        if (value == null) return null;
        final String text = value.trim().toLowerCase(Locale.ROOT);
        if (text.startsWith("#")) {
            final int space = text.indexOf(' ');
            final String hex = text.substring(1, space < 0 ? text.length() : space);
            try {
                if (hex.length() == 3 || hex.length() == 4) {
                    final int r = Character.digit(hex.charAt(0), 16) * 17, g = Character.digit(hex.charAt(1), 16) * 17;
                    final int b = Character.digit(hex.charAt(2), 16) * 17;
                    final int a = hex.length() == 4 ? Character.digit(hex.charAt(3), 16) * 17 : 255;
                    if (r < 0 || g < 0 || b < 0 || a < 0) return null;
                    return a << 24 | r << 16 | g << 8 | b;
                }
                if (hex.length() == 6) return 0xff000000 | Integer.parseInt(hex, 16);
                if (hex.length() == 8) {
                    final long rgba = Long.parseLong(hex, 16);
                    return (int) ((rgba & 0xff) << 24 | rgba >>> 8);
                }
            } catch (NumberFormatException error) {
                return null;
            }
            return null;
        }
        if (text.startsWith("rgb(") || text.startsWith("rgba(")) {
            final int open = text.indexOf('('), close = text.lastIndexOf(')');
            if (close < open) return null;
            final String[] parts = text.substring(open + 1, close).split("[\\s,/]+");
            if (parts.length < 3) return null;
            try {
                final int r = channel(parts[0]), g = channel(parts[1]), b = channel(parts[2]);
                final int a = parts.length > 3 ? Math.round(255 * clamp(fraction(parts[3]))) : 255;
                return a << 24 | r << 16 | g << 8 | b;
            } catch (NumberFormatException error) {
                return null;
            }
        }
        return NAMED.get(text);
    }

    private static int channel(String text) {
        final float value = text.endsWith("%") ? Float.parseFloat(text.substring(0, text.length() - 1)) * 2.55f
                : Float.parseFloat(text);
        return Math.max(0, Math.min(255, Math.round(value)));
    }

    /** A number or percentage as a fraction; "50%" and "0.5" are equal. */
    static float fraction(String text) {
        final String value = text.trim();
        return value.endsWith("%") ? Float.parseFloat(value.substring(0, value.length() - 1)) / 100f
                : Float.parseFloat(value);
    }

    static float clamp(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    /** Declarations of a style attribute or CSS block; later declarations win. */
    static Map<String, String> declarations(String text) {
        final Map<String, String> result = new LinkedHashMap<>();
        if (text == null) return result;
        for (String declaration : text.split(";")) {
            final int colon = declaration.indexOf(':');
            if (colon <= 0) continue;
            String value = declaration.substring(colon + 1).trim();
            final int important = value.toLowerCase(Locale.ROOT).indexOf("!important");
            if (important >= 0) value = value.substring(0, important).trim();
            result.put(declaration.substring(0, colon).trim().toLowerCase(Locale.ROOT), value);
        }
        return result;
    }

    /**
     * Rules of a style sheet. Selectors other than one compound of a type, a class and an ID
     * (combinators, attributes, pseudo-classes) and at-rules are skipped.
     */
    static List<Rule> css(String text) {
        final List<Rule> rules = new ArrayList<>();
        if (text == null) return rules;
        final String sheet = text.replaceAll("(?s)/\\*.*?\\*/", "");
        int at = 0;
        while (at < sheet.length()) {
            final int open = sheet.indexOf('{', at);
            if (open < 0) break;
            final String selectors = sheet.substring(at, open).trim();
            if (selectors.startsWith("@")) {
                at = skipBlock(sheet, open);
                continue;
            }
            final int close = sheet.indexOf('}', open);
            if (close < 0) break;
            final Map<String, String> declarations = declarations(sheet.substring(open + 1, close));
            for (String selector : selectors.split(",")) {
                final Rule rule = rule(selector.trim(), declarations);
                if (rule != null) rules.add(rule);
            }
            at = close + 1;
        }
        return rules;
    }

    private static int skipBlock(String sheet, int open) {
        int depth = 0;
        for (int index = open; index < sheet.length(); index++) {
            if (sheet.charAt(index) == '{') depth++;
            else if (sheet.charAt(index) == '}' && --depth == 0) return index + 1;
        }
        return sheet.length();
    }

    private static Rule rule(String selector, Map<String, String> declarations) {
        if (selector.isEmpty() || !selector.matches("[*A-Za-z0-9_.#-]+")) return null;
        String type = null, className = null, id = null;
        int at = 0;
        while (at < selector.length()) {
            final char kind = selector.charAt(at);
            int end = at + 1;
            while (end < selector.length() && selector.charAt(end) != '.' && selector.charAt(end) != '#') end++;
            final String name = kind == '.' || kind == '#' ? selector.substring(at + 1, end) : selector.substring(at, end);
            if (name.isEmpty()) return null;
            if (kind == '.') {
                if (className != null) return null;
                className = name;
            } else if (kind == '#') {
                if (id != null) return null;
                id = name;
            } else if (at == 0) {
                type = name.equals("*") ? null : name;
            } else {
                return null;
            }
            at = end;
        }
        return new Rule(type, className, id, declarations);
    }

    /**
     * A length in user units. Absolute units use CSS's 96 px per inch; font-relative units use a
     * 16 px font; percentages resolve against {@code reference}. Invalid text yields {@code fallback}.
     */
    static float length(String text, float reference, float fallback) {
        if (text == null) return fallback;
        final String value = text.trim();
        if (value.isEmpty()) return fallback;
        final Numbers in = new Numbers(value);
        final float number = in.number();
        if (in.failed()) return fallback;
        final float unit = switch (value.substring(in.position()).trim().toLowerCase(Locale.ROOT)) {
            case "", "px" -> 1f;
            case "%" -> reference / 100f;
            case "pt" -> 4f / 3f;
            case "pc" -> 16f;
            case "in" -> 96f;
            case "cm" -> 96f / 2.54f;
            case "mm" -> 96f / 25.4f;
            case "em" -> 16f;
            case "ex" -> 8f;
            default -> Float.NaN;
        };
        return Float.isNaN(unit) ? fallback : number * unit;
    }

    /** A whitespace- or comma-separated number list, or null when any entry is invalid. */
    static float[] numbers(String text) {
        if (text == null) return null;
        final Numbers in = new Numbers(text);
        final List<Float> values = new ArrayList<>();
        while (true) {
            in.skipSeparators();
            if (in.end()) break;
            values.add(in.number());
            if (in.failed()) return null;
        }
        final float[] result = new float[values.size()];
        for (int index = 0; index < result.length; index++) result[index] = values.get(index);
        return result;
    }

    static boolean isCommand(char c) {
        return "MmZzLlHhVvCcSsQqTtAa".indexOf(c) >= 0;
    }

    /** Number scanner for path data and attribute lists (whitespace and commas separate). */
    static final class Numbers {
        private final String text;
        private int at;
        private boolean failed;

        Numbers(String text) {
            this.text = text;
        }

        boolean end() {
            return at >= text.length();
        }

        char peek() {
            return text.charAt(at);
        }

        void advance() {
            at++;
        }

        boolean failed() {
            return failed;
        }

        int position() {
            return at;
        }

        void skipSeparators() {
            while (at < text.length() && (Character.isWhitespace(text.charAt(at)) || text.charAt(at) == ',')) at++;
        }

        boolean startsNumber() {
            if (at >= text.length()) return false;
            final char c = text.charAt(at);
            return c == '-' || c == '+' || c == '.' || Character.isDigit(c);
        }

        /** Arc flags may be written without separators. */
        int flag() {
            skipSeparators();
            if (at < text.length() && (text.charAt(at) == '0' || text.charAt(at) == '1')) return text.charAt(at++) - '0';
            failed = true;
            return -1;
        }

        float number() {
            skipSeparators();
            final int start = at;
            if (at < text.length() && (text.charAt(at) == '-' || text.charAt(at) == '+')) at++;
            boolean digits = false, dot = false;
            while (at < text.length()) {
                final char c = text.charAt(at);
                if (Character.isDigit(c)) {
                    digits = true;
                } else if (c == '.' && !dot) {
                    dot = true;
                } else {
                    break;
                }
                at++;
            }
            if (digits && at < text.length() && (text.charAt(at) == 'e' || text.charAt(at) == 'E')) {
                int exponent = at + 1;
                if (exponent < text.length() && (text.charAt(exponent) == '-' || text.charAt(exponent) == '+')) exponent++;
                if (exponent < text.length() && Character.isDigit(text.charAt(exponent))) {
                    at = exponent;
                    while (at < text.length() && Character.isDigit(text.charAt(at))) at++;
                }
            }
            if (!digits) {
                failed = true;
                at = start;
                return 0;
            }
            try {
                return Float.parseFloat(text.substring(start, at));
            } catch (NumberFormatException error) {
                failed = true;
                return 0;
            }
        }
    }

    /** CSS color keywords. */
    private static final Map<String, Integer> NAMED = named(
            "aliceblue f0f8ff antiquewhite faebd7 aqua 00ffff aquamarine 7fffd4 azure f0ffff beige f5f5dc bisque ffe4c4 " +
            "black 000000 blanchedalmond ffebcd blue 0000ff blueviolet 8a2be2 brown a52a2a burlywood deb887 cadetblue 5f9ea0 " +
            "chartreuse 7fff00 chocolate d2691e coral ff7f50 cornflowerblue 6495ed cornsilk fff8dc crimson dc143c cyan 00ffff " +
            "darkblue 00008b darkcyan 008b8b darkgoldenrod b8860b darkgray a9a9a9 darkgreen 006400 darkgrey a9a9a9 " +
            "darkkhaki bdb76b darkmagenta 8b008b darkolivegreen 556b2f darkorange ff8c00 darkorchid 9932cc darkred 8b0000 " +
            "darksalmon e9967a darkseagreen 8fbc8f darkslateblue 483d8b darkslategray 2f4f4f darkslategrey 2f4f4f " +
            "darkturquoise 00ced1 darkviolet 9400d3 deeppink ff1493 deepskyblue 00bfff dimgray 696969 dimgrey 696969 " +
            "dodgerblue 1e90ff firebrick b22222 floralwhite fffaf0 forestgreen 228b22 fuchsia ff00ff gainsboro dcdcdc " +
            "ghostwhite f8f8ff gold ffd700 goldenrod daa520 gray 808080 green 008000 greenyellow adff2f grey 808080 " +
            "honeydew f0fff0 hotpink ff69b4 indianred cd5c5c indigo 4b0082 ivory fffff0 khaki f0e68c lavender e6e6fa " +
            "lavenderblush fff0f5 lawngreen 7cfc00 lemonchiffon fffacd lightblue add8e6 lightcoral f08080 lightcyan e0ffff " +
            "lightgoldenrodyellow fafad2 lightgray d3d3d3 lightgreen 90ee90 lightgrey d3d3d3 lightpink ffb6c1 " +
            "lightsalmon ffa07a lightseagreen 20b2aa lightskyblue 87cefa lightslategray 778899 lightslategrey 778899 " +
            "lightsteelblue b0c4de lightyellow ffffe0 lime 00ff00 limegreen 32cd32 linen faf0e6 magenta ff00ff maroon 800000 " +
            "mediumaquamarine 66cdaa mediumblue 0000cd mediumorchid ba55d3 mediumpurple 9370db mediumseagreen 3cb371 " +
            "mediumslateblue 7b68ee mediumspringgreen 00fa9a mediumturquoise 48d1cc mediumvioletred c71585 " +
            "midnightblue 191970 mintcream f5fffa mistyrose ffe4e1 moccasin ffe4b5 navajowhite ffdead navy 000080 " +
            "oldlace fdf5e6 olive 808000 olivedrab 6b8e23 orange ffa500 orangered ff4500 orchid da70d6 palegoldenrod eee8aa " +
            "palegreen 98fb98 paleturquoise afeeee palevioletred db7093 papayawhip ffefd5 peachpuff ffdab9 peru cd853f " +
            "pink ffc0cb plum dda0dd powderblue b0e0e6 purple 800080 rebeccapurple 663399 red ff0000 rosybrown bc8f8f " +
            "royalblue 4169e1 saddlebrown 8b4513 salmon fa8072 sandybrown f4a460 seagreen 2e8b57 seashell fff5ee " +
            "sienna a0522d silver c0c0c0 skyblue 87ceeb slateblue 6a5acd slategray 708090 slategrey 708090 snow fffafa " +
            "springgreen 00ff7f steelblue 4682b4 tan d2b48c teal 008080 thistle d8bfd8 tomato ff6347 turquoise 40e0d0 " +
            "violet ee82ee wheat f5deb3 white ffffff whitesmoke f5f5f5 yellow ffff00 yellowgreen 9acd32 ");

    private static Map<String, Integer> named(String table) {
        final String[] words = table.trim().split("\\s+");
        final Map<String, Integer> result = new java.util.HashMap<>();
        for (int index = 0; index + 1 < words.length; index += 2) {
            result.put(words[index], 0xff000000 | Integer.parseInt(words[index + 1], 16));
        }
        result.put("transparent", 0);
        return Map.copyOf(result);
    }
}

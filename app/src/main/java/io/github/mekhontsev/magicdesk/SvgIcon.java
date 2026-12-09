package io.github.mekhontsev.magicdesk;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * Rasterizes the static SVG subset used by Linux application icon themes.
 *
 * <p>Shapes, groups, {@code use}, transforms, CSS styling, solid and gradient paint, strokes,
 * dashes, opacity and clip paths are drawn. An element that needs a filter or mask is omitted
 * with its content, as are text, images and patterns. Unreadable artwork yields no icon.
 */
final class SvgIcon {
    private static final int SOURCE_LIMIT = 1024 * 1024;
    private static final int MAX_RENDERED = 50_000;
    private static final int MAX_REFERENCES = 16;
    private static final Set<String> SHAPES = Set.of("path", "rect", "circle", "ellipse", "line", "polyline",
            "polygon");
    private static final Set<String> CONTAINERS = Set.of("svg", "g", "a", "switch");

    private final SvgDocument.Element root;
    private final SvgStyles styles;
    private final Map<String, SvgDocument.Element> ids = new HashMap<>();
    private final Set<SvgDocument.Element> active = new HashSet<>();
    private float viewportWidth, viewportHeight;
    private int rendered;

    /** Whether the bytes are SVG or gzip-compressed SVG, as Shroot identifies scalable artwork. */
    static boolean accepts(byte[] bytes) {
        if (gzip(bytes)) return true;
        return new String(bytes, 0, Math.min(bytes.length, 4096), StandardCharsets.ISO_8859_1).contains("<svg");
    }

    /** A square rendering, or null for unreadable artwork. */
    static Bitmap render(byte[] bytes, int size) {
        try {
            final SvgDocument.Element root = SvgDocument.parse(new String(source(bytes), StandardCharsets.UTF_8));
            return root.name.equals("svg") ? new SvgIcon(root).draw(size) : null;
        } catch (IOException | RuntimeException error) {
            return null;
        }
    }

    private static boolean gzip(byte[] bytes) {
        return bytes.length >= 2 && (bytes[0] & 0xff) == 0x1f && (bytes[1] & 0xff) == 0x8b;
    }

    private static byte[] source(byte[] bytes) throws IOException {
        if (!gzip(bytes)) return bytes;
        try (InputStream input = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            final byte[] result = input.readNBytes(SOURCE_LIMIT + 1);
            if (result.length > SOURCE_LIMIT) throw new IOException("Inflated SVG exceeds its limit");
            return result;
        }
    }

    private SvgIcon(SvgDocument.Element root) {
        this.root = root;
        styles = new SvgStyles(root);
        index(root);
    }

    private void index(SvgDocument.Element element) {
        final String id = element.attribute("id");
        if (id != null) ids.putIfAbsent(id.trim(), element);
        for (SvgDocument.Element child : element.children) index(child);
    }

    private Bitmap draw(int size) {
        final RectF content = box(root.attribute("viewBox"));
        if (content != null) {
            viewportWidth = content.width();
            viewportHeight = content.height();
        } else {
            viewportWidth = SvgParsing.length(root.attribute("width"), Float.NaN, Float.NaN);
            viewportHeight = SvgParsing.length(root.attribute("height"), Float.NaN, Float.NaN);
            if (!(viewportWidth > 0) || !(viewportHeight > 0)) return null;
        }
        final Matrix matrix = viewport(content != null ? content : new RectF(0, 0, viewportWidth, viewportHeight),
                size, size, root.attribute("preserveAspectRatio"));
        final Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        render(new Canvas(bitmap), matrix, root, Map.of());
        return bitmap;
    }

    private static RectF box(String value) {
        final float[] numbers = SvgParsing.numbers(value);
        if (numbers == null || numbers.length != 4 || !(numbers[2] > 0) || !(numbers[3] > 0)) return null;
        return new RectF(numbers[0], numbers[1], numbers[0] + numbers[2], numbers[1] + numbers[3]);
    }

    /** Maps a view box into a viewport, as {@code preserveAspectRatio} specifies. */
    private static Matrix viewport(RectF content, float width, float height, String aspect) {
        final String[] words = aspect == null ? new String[0] : aspect.trim().split("\\s+");
        final int first = words.length > 0 && words[0].equals("defer") ? 1 : 0;
        String align = words.length > first && !words[first].isEmpty() ? words[first] : "xMidYMid";
        if (!align.equals("none") && !align.matches("x(Min|Mid|Max)Y(Min|Mid|Max)")) align = "xMidYMid";
        final boolean slice = words.length > first + 1 && words[first + 1].equals("slice");
        float sx = width / content.width(), sy = height / content.height();
        if (!align.equals("none")) sx = sy = slice ? Math.max(sx, sy) : Math.min(sx, sy);
        float tx = -content.left * sx, ty = -content.top * sy;
        if (align.startsWith("xMid")) tx += (width - content.width() * sx) / 2;
        else if (align.startsWith("xMax")) tx += width - content.width() * sx;
        if (align.endsWith("YMid")) ty += (height - content.height() * sy) / 2;
        else if (align.endsWith("YMax")) ty += height - content.height() * sy;
        final Matrix matrix = new Matrix();
        matrix.setScale(sx, sy);
        matrix.postTranslate(tx, ty);
        return matrix;
    }

    private void render(Canvas canvas, Matrix parentMatrix, SvgDocument.Element element, Map<String, String> parent) {
        if (++rendered > MAX_RENDERED) throw new IllegalArgumentException("SVG is too complex");
        final String name = element.name;
        final boolean shape = SHAPES.contains(name);
        if (!shape && !CONTAINERS.contains(name) && !name.equals("use")) return;
        final Map<String, String> style = styles.computed(element, parent);
        if ("none".equals(style.get("display")) || effect(style.get("filter")) || effect(style.get("mask"))) return;
        final Matrix matrix = new Matrix(parentMatrix);
        if (element != root) matrix.preConcat(transform(element.attribute("transform")));
        if (name.equals("use")) {
            matrix.preTranslate(length(element, "x", viewportWidth, 0), length(element, "y", viewportHeight, 0));
        } else if (name.equals("svg") && element != root) {
            matrix.preTranslate(length(element, "x", viewportWidth, 0), length(element, "y", viewportHeight, 0));
            final RectF content = box(element.attribute("viewBox"));
            final float width = length(element, "width", viewportWidth, viewportWidth);
            final float height = length(element, "height", viewportHeight, viewportHeight);
            if (content != null && width > 0 && height > 0) {
                matrix.preConcat(viewport(content, width, height, element.attribute("preserveAspectRatio")));
            }
        }
        final Path geometry = shape ? geometry(element) : null;
        if (shape && geometry == null) return;
        final RectF bounds = geometry == null ? null : bounds(geometry);
        final int saved = canvas.save();
        try {
            canvas.setMatrix(matrix);
            final Path clip = clip(style.get("clip-path"), bounds);
            if (clip != null) canvas.clipPath(clip);
            final float opacity = fraction(style.get("opacity"), 1);
            if (opacity <= 0) return;
            if (opacity < 1) canvas.saveLayerAlpha(null, Math.round(opacity * 255));
            if (shape) {
                drawShape(canvas, matrix, geometry, bounds, style);
            } else if (name.equals("use")) {
                use(canvas, matrix, element, style);
            } else {
                for (SvgDocument.Element child : element.children) {
                    if (name.equals("switch") && !renderable(child.name)) continue;
                    render(canvas, matrix, child, style);
                    if (name.equals("switch")) break;
                }
            }
        } finally {
            canvas.restoreToCount(saved);
        }
    }

    private static boolean renderable(String name) {
        return SHAPES.contains(name) || CONTAINERS.contains(name) || name.equals("use");
    }

    private static boolean effect(String value) {
        return value != null && !value.isBlank() && !value.trim().equalsIgnoreCase("none");
    }

    private void use(Canvas canvas, Matrix matrix, SvgDocument.Element element, Map<String, String> style) {
        final SvgDocument.Element target = reference(element.href());
        if (target == null || active.size() >= MAX_REFERENCES || !active.add(target)) return;
        try {
            if (target.name.equals("symbol")) {
                final Map<String, String> symbol = styles.computed(target, style);
                for (SvgDocument.Element child : target.children) render(canvas, matrix, child, symbol);
            } else {
                render(canvas, matrix, target, style);
            }
        } finally {
            active.remove(target);
        }
    }

    private void drawShape(Canvas canvas, Matrix matrix, Path path, RectF bounds, Map<String, String> style) {
        final String visibility = style.get("visibility");
        if ("hidden".equals(visibility) || "collapse".equals(visibility)) return;
        path.setFillType("evenodd".equals(style.get("fill-rule")) ? Path.FillType.EVEN_ODD : Path.FillType.WINDING);
        final Paint fill = paint(style.getOrDefault("fill", "black"), style, bounds,
                fraction(style.get("fill-opacity"), 1));
        if (fill != null) {
            fill.setStyle(Paint.Style.FILL);
            canvas.drawPath(path, fill);
        }
        final float width = SvgParsing.length(style.get("stroke-width"), diagonal(), 1);
        final Paint stroke = width > 0 ? paint(style.getOrDefault("stroke", "none"), style, bounds,
                fraction(style.get("stroke-opacity"), 1)) : null;
        if (stroke == null) return;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(width);
        stroke.setStrokeCap(switch (style.getOrDefault("stroke-linecap", "butt")) {
            case "round" -> Paint.Cap.ROUND;
            case "square" -> Paint.Cap.SQUARE;
            default -> Paint.Cap.BUTT;
        });
        stroke.setStrokeJoin(switch (style.getOrDefault("stroke-linejoin", "miter")) {
            case "round" -> Paint.Join.ROUND;
            case "bevel" -> Paint.Join.BEVEL;
            default -> Paint.Join.MITER;
        });
        final float miter = number(style.get("stroke-miterlimit"), 4);
        if (miter >= 1) stroke.setStrokeMiter(miter);
        dash(stroke, style, matrix);
        canvas.drawPath(path, stroke);
    }

    private void dash(Paint paint, Map<String, String> style, Matrix matrix) {
        final String value = style.get("stroke-dasharray");
        if (value == null || value.isBlank() || value.trim().equalsIgnoreCase("none")) return;
        final String[] parts = value.trim().split("[\\s,]+");
        final float[] intervals = new float[parts.length % 2 == 0 ? parts.length : parts.length * 2];
        float period = 0;
        for (int index = 0; index < intervals.length; index++) {
            final float interval = SvgParsing.length(parts[index % parts.length], diagonal(), Float.NaN);
            if (!(interval >= 0)) return;
            intervals[index] = interval;
            period += interval;
        }
        // A sub-pixel period would only multiply segments of what renders as a solid stroke.
        if (!(matrix.mapRadius(period) >= 0.5f)) return;
        paint.setPathEffect(new DashPathEffect(intervals,
                SvgParsing.length(style.get("stroke-dashoffset"), diagonal(), 0)));
    }

    private Paint paint(String value, Map<String, String> style, RectF bounds, float opacity) {
        String text = value.trim();
        if (text.startsWith("url(")) {
            final int close = text.indexOf(')');
            if (close < 0) return null;
            final SvgDocument.Element server = reference(text.substring(4, close));
            if (server != null && (server.name.equals("linearGradient") || server.name.equals("radialGradient"))) {
                return gradient(server, bounds, opacity);
            }
            text = text.substring(close + 1).trim();
            if (text.isEmpty()) return null;
        }
        if (text.equalsIgnoreCase("none")) return null;
        final Integer color = text.equalsIgnoreCase("currentColor") ? current(style) : SvgParsing.color(text);
        return color == null ? null : solid(color, opacity);
    }

    private static Integer current(Map<String, String> style) {
        final Integer color = SvgParsing.color(style.get("color"));
        return color != null ? color : Color.BLACK;
    }

    private static Paint solid(int color, float opacity) {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(color);
        paint.setAlpha(Math.round(Color.alpha(color) * opacity));
        return paint;
    }

    private Paint gradient(SvgDocument.Element element, RectF bounds, float opacity) {
        final List<SvgDocument.Element> chain = new ArrayList<>();
        for (SvgDocument.Element current = element; current != null && chain.size() < MAX_REFERENCES
                && !chain.contains(current); current = gradientReference(current)) {
            chain.add(current);
        }
        final boolean box = !"userSpaceOnUse".equals(trimmed(inherited(chain, "gradientUnits")));
        if (box && (bounds == null || !(bounds.width() > 0) || !(bounds.height() > 0))) return null;
        List<SvgDocument.Element> stops = List.of();
        for (SvgDocument.Element current : chain) {
            stops = current.children.stream().filter(child -> child.name.equals("stop")).toList();
            if (!stops.isEmpty()) break;
        }
        if (stops.isEmpty()) return null;
        final int[] colors = new int[stops.size()];
        final float[] offsets = new float[stops.size()];
        float previous = 0;
        for (int index = 0; index < colors.length; index++) {
            final SvgDocument.Element stop = stops.get(index);
            final Map<String, String> style = styles.computed(stop, Map.of());
            final String stopColor = style.getOrDefault("stop-color", "black");
            Integer color = stopColor.equalsIgnoreCase("currentColor") ? current(style) : SvgParsing.color(stopColor);
            if (color == null) color = Color.BLACK;
            final int alpha = Math.round(Color.alpha(color) * fraction(style.get("stop-opacity"), 1));
            colors[index] = color & 0xffffff | alpha << 24;
            previous = offsets[index] = Math.max(previous, fraction(stop.attribute("offset"), 0));
        }
        if (colors.length == 1) return solid(colors[0], opacity);
        final Shader.TileMode tile = switch (String.valueOf(trimmed(inherited(chain, "spreadMethod")))) {
            case "reflect" -> Shader.TileMode.MIRROR;
            case "repeat" -> Shader.TileMode.REPEAT;
            default -> Shader.TileMode.CLAMP;
        };
        final float width = box ? 1 : viewportWidth, height = box ? 1 : viewportHeight;
        final float radius = box ? 1 : diagonal();
        final Shader shader;
        if (element.name.equals("linearGradient")) {
            final float x1 = coordinate(chain, "x1", "0%", width), y1 = coordinate(chain, "y1", "0%", height);
            final float x2 = coordinate(chain, "x2", "100%", width), y2 = coordinate(chain, "y2", "0%", height);
            if (x1 == x2 && y1 == y2) return solid(colors[colors.length - 1], opacity);
            shader = new LinearGradient(x1, y1, x2, y2, colors, offsets, tile);
        } else {
            final float cx = coordinate(chain, "cx", "50%", width), cy = coordinate(chain, "cy", "50%", height);
            final float r = coordinate(chain, "r", "50%", radius);
            float fx = coordinate(chain, "fx", null, width), fy = coordinate(chain, "fy", null, height);
            if (Float.isNaN(fx)) fx = cx;
            if (Float.isNaN(fy)) fy = cy;
            if (!(r > 0)) return solid(colors[colors.length - 1], opacity);
            // As in SVG 1.1, a focal point outside the end circle moves onto it.
            final double distance = Math.hypot(fx - cx, fy - cy);
            if (distance > r * 0.999) {
                final float scale = (float) (r * 0.999 / distance);
                fx = cx + (fx - cx) * scale;
                fy = cy + (fy - cy) * scale;
            }
            if (fx == cx && fy == cy) {
                shader = new RadialGradient(cx, cy, r, colors, offsets, tile);
            } else {
                final long[] packed = new long[colors.length];
                for (int index = 0; index < colors.length; index++) packed[index] = Color.pack(colors[index]);
                shader = new RadialGradient(fx, fy, 0, cx, cy, r, packed, offsets, tile);
            }
        }
        final Matrix local = new Matrix();
        if (box) {
            local.setTranslate(bounds.left, bounds.top);
            local.preScale(bounds.width(), bounds.height());
        }
        local.preConcat(transform(inherited(chain, "gradientTransform")));
        shader.setLocalMatrix(local);
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setShader(shader);
        paint.setAlpha(Math.round(255 * opacity));
        return paint;
    }

    private SvgDocument.Element gradientReference(SvgDocument.Element element) {
        final SvgDocument.Element target = reference(element.href());
        return target != null && (target.name.equals("linearGradient") || target.name.equals("radialGradient"))
                ? target : null;
    }

    private static String inherited(List<SvgDocument.Element> chain, String attribute) {
        for (SvgDocument.Element element : chain) {
            final String value = element.attribute(attribute);
            if (value != null) return value;
        }
        return null;
    }

    private static float coordinate(List<SvgDocument.Element> chain, String attribute, String initial,
            float reference) {
        final String value = inherited(chain, attribute);
        final float fallback = initial == null ? Float.NaN : SvgParsing.length(initial, reference, 0);
        return SvgParsing.length(value, reference, fallback);
    }

    /** The union of a clip path's shapes in the referencing element's user space, or null. */
    private Path clip(String value, RectF bounds) {
        final String text = value == null ? "" : value.trim();
        final int close = text.indexOf(')');
        if (!text.startsWith("url(") || close < 0) return null;
        final SvgDocument.Element element = reference(text.substring(4, close));
        if (element == null || !element.name.equals("clipPath") || !active.add(element)) return null;
        try {
            final Matrix units = transform(element.attribute("transform"));
            if ("objectBoundingBox".equals(trimmed(element.attribute("clipPathUnits")))) {
                // A group has no box here; its content is drawn unclipped.
                if (bounds == null || !(bounds.width() > 0) || !(bounds.height() > 0)) return null;
                units.preTranslate(bounds.left, bounds.top);
                units.preScale(bounds.width(), bounds.height());
            }
            final Map<String, String> clipStyle = styles.computed(element, Map.of());
            Path result = null;
            for (SvgDocument.Element child : element.children) {
                SvgDocument.Element shape = child;
                final Matrix matrix = new Matrix(units);
                matrix.preConcat(transform(child.attribute("transform")));
                Map<String, String> style = styles.computed(child, clipStyle);
                if (child.name.equals("use")) {
                    shape = reference(child.href());
                    if (shape == null) continue;
                    matrix.preTranslate(length(child, "x", viewportWidth, 0), length(child, "y", viewportHeight, 0));
                    matrix.preConcat(transform(shape.attribute("transform")));
                    style = styles.computed(shape, style);
                }
                if (!SHAPES.contains(shape.name) || "none".equals(style.get("display"))
                        || "hidden".equals(style.get("visibility"))) continue;
                final Path path = geometry(shape);
                if (path == null) continue;
                path.setFillType("evenodd".equals(style.get("clip-rule"))
                        ? Path.FillType.EVEN_ODD : Path.FillType.WINDING);
                path.transform(matrix);
                if (result == null) result = path;
                else result.op(path, Path.Op.UNION);
            }
            // A clip path without shapes clips everything.
            return result != null ? result : new Path();
        } finally {
            active.remove(element);
        }
    }

    private Path geometry(SvgDocument.Element element) {
        final Path path = new Path();
        switch (element.name) {
            case "path" -> SvgParsing.path(element.attribute("d"), new SvgParsing.PathSink() {
                @Override public void moveTo(float x, float y) { path.moveTo(x, y); }
                @Override public void lineTo(float x, float y) { path.lineTo(x, y); }
                @Override public void cubicTo(float x1, float y1, float x2, float y2, float x, float y) {
                    path.cubicTo(x1, y1, x2, y2, x, y);
                }
                @Override public void quadTo(float x1, float y1, float x, float y) { path.quadTo(x1, y1, x, y); }
                @Override public void close() { path.close(); }
            });
            case "rect" -> {
                final float x = length(element, "x", viewportWidth, 0), y = length(element, "y", viewportHeight, 0);
                final float width = length(element, "width", viewportWidth, 0);
                final float height = length(element, "height", viewportHeight, 0);
                if (!(width > 0) || !(height > 0)) return null;
                float rx = length(element, "rx", viewportWidth, -1), ry = length(element, "ry", viewportHeight, -1);
                if (rx < 0) rx = Math.max(ry, 0);
                if (ry < 0) ry = rx;
                rx = Math.min(rx, width / 2);
                ry = Math.min(ry, height / 2);
                final RectF rect = new RectF(x, y, x + width, y + height);
                if (rx > 0 && ry > 0) path.addRoundRect(rect, rx, ry, Path.Direction.CW);
                else path.addRect(rect, Path.Direction.CW);
            }
            case "circle" -> {
                final float r = length(element, "r", diagonal(), 0);
                if (!(r > 0)) return null;
                path.addCircle(length(element, "cx", viewportWidth, 0), length(element, "cy", viewportHeight, 0), r,
                        Path.Direction.CW);
            }
            case "ellipse" -> {
                float rx = length(element, "rx", viewportWidth, -1), ry = length(element, "ry", viewportHeight, -1);
                if (rx < 0) rx = ry;
                if (ry < 0) ry = rx;
                if (!(rx > 0) || !(ry > 0)) return null;
                final float cx = length(element, "cx", viewportWidth, 0), cy = length(element, "cy", viewportHeight, 0);
                path.addOval(new RectF(cx - rx, cy - ry, cx + rx, cy + ry), Path.Direction.CW);
            }
            case "line" -> {
                path.moveTo(length(element, "x1", viewportWidth, 0), length(element, "y1", viewportHeight, 0));
                path.lineTo(length(element, "x2", viewportWidth, 0), length(element, "y2", viewportHeight, 0));
            }
            case "polyline", "polygon" -> {
                final float[] points = SvgParsing.numbers(element.attribute("points"));
                if (points == null || points.length < 4) return null;
                path.moveTo(points[0], points[1]);
                for (int index = 2; index + 1 < points.length; index += 2) path.lineTo(points[index], points[index + 1]);
                if (element.name.equals("polygon")) path.close();
            }
            default -> {
                return null;
            }
        }
        return path;
    }

    private static RectF bounds(Path path) {
        final RectF bounds = new RectF();
        path.computeBounds(bounds, true);
        return bounds;
    }

    private SvgDocument.Element reference(String value) {
        if (value == null) return null;
        String text = value.trim();
        if (text.length() >= 2 && (text.charAt(0) == '\'' || text.charAt(0) == '"')
                && text.charAt(text.length() - 1) == text.charAt(0)) {
            text = text.substring(1, text.length() - 1).trim();
        }
        return text.startsWith("#") ? ids.get(text.substring(1)) : null;
    }

    private static Matrix transform(String value) {
        final Matrix matrix = new Matrix();
        final float[] m = value == null ? null : SvgParsing.transform(value);
        if (m != null) matrix.setValues(new float[] {m[0], m[2], m[4], m[1], m[3], m[5], 0, 0, 1});
        return matrix;
    }

    private float diagonal() {
        return (float) Math.sqrt((viewportWidth * viewportWidth + viewportHeight * viewportHeight) / 2);
    }

    private static float length(SvgDocument.Element element, String attribute, float reference, float fallback) {
        return SvgParsing.length(element.attribute(attribute), reference, fallback);
    }

    private static float fraction(String value, float fallback) {
        if (value == null) return fallback;
        try {
            final float result = SvgParsing.fraction(value);
            return Float.isNaN(result) ? fallback : SvgParsing.clamp(result);
        } catch (NumberFormatException error) {
            return fallback;
        }
    }

    private static float number(String value, float fallback) {
        if (value == null) return fallback;
        try {
            return Float.parseFloat(value.trim());
        } catch (NumberFormatException error) {
            return fallback;
        }
    }

    private static String trimmed(String value) {
        return value == null ? null : value.trim();
    }
}

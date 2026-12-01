package io.github.mekhontsev.magicdesk;

import org.json.JSONException;
import org.json.JSONTokener;

/**
 * Parses untrusted JSON with a nesting limit. org.json recurses per nested value, so an unbounded
 * request of brackets would otherwise overflow the worker's stack and terminate the process.
 */
final class BoundedJsonTokener extends JSONTokener {
    static final int REQUEST_DEPTH = 64;
    private final int mMaximumDepth;
    private int mDepth;

    BoundedJsonTokener(String text, int maximumDepth) {
        super(text);
        mMaximumDepth = maximumDepth;
    }

    @Override public Object nextValue() throws JSONException {
        if (++mDepth > mMaximumDepth) throw new JSONException("JSON nesting is too deep");
        try { return super.nextValue(); } finally { mDepth--; }
    }

    /** Exactly one object, with nothing after it. */
    static org.json.JSONObject object(String text, int maximumDepth) throws JSONException {
        final BoundedJsonTokener tokens = new BoundedJsonTokener(text, maximumDepth);
        final Object value = tokens.nextValue();
        if (!(value instanceof org.json.JSONObject object) || tokens.nextClean() != 0) {
            throw new JSONException("Expected one JSON object");
        }
        return object;
    }
}

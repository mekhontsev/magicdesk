package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.json.JSONException;
import org.junit.Test;

public final class BoundedJsonTokenerTest {
    @Test public void deeplyNestedRequestsFailAsParseErrorsInsteadOfOverflowingTheStack() throws Exception {
        assertTrue(BoundedJsonTokener.object("{\"a\":[[1]]}", 64).has("a"));
        final String deep = "{\"a\":" + "[".repeat(65) + "0" + "]".repeat(65) + "}";
        final JSONException error = assertThrows(JSONException.class,
                () -> BoundedJsonTokener.object(deep, BoundedJsonTokener.REQUEST_DEPTH));
        assertTrue(error.getMessage(), error.getMessage().contains("too deep"));
        assertThrows(JSONException.class, () -> BoundedJsonTokener.object("{} {}", 64));
        assertThrows(JSONException.class, () -> BoundedJsonTokener.object("[]", 64));
    }
}

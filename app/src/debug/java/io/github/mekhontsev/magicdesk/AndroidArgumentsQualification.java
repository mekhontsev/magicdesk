package io.github.mekhontsev.magicdesk;

import android.annotation.TargetApi;
import android.app.appsearch.GenericDocument;
import android.content.Intent;
import java.math.BigInteger;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Exercises Android's actual property and Bundle representations without dispatching an operation. */
@TargetApi(36)
final class AndroidArgumentsQualification {
    private interface Check { void run() throws Exception; }
    private static void rejects(String property, Check check) throws Exception {
        try { check.run(); }
        catch (IllegalArgumentException | JSONException expected) {
            if (expected.getMessage() != null && expected.getMessage().contains(property)) return;
            throw new AssertionError("Missing property in error: " + property, expected);
        }
        throw new AssertionError("Invalid " + property + " accepted");
    }

    private static GenericDocument.Builder<?> document() {
        return new GenericDocument.Builder<>("test", "arguments", "test");
    }

    public static void main(String[] args) throws Exception {
        if (MagicDeskAppFunctionService.displayArguments(document().build()).length() != 0
                || MagicDeskAppFunctionService.displayArguments(document().setPropertyLong("displayId", 0).build())
                        .getInt("displayId") != 0) throw new AssertionError("Valid display selection");
        rejects("displayId", () -> MagicDeskAppFunctionService.displayArguments(
                document().setPropertyString("displayId", "2").build()));
        rejects("displayId", () -> MagicDeskAppFunctionService.displayArguments(
                document().setPropertyLong("displayId", 1, 2).build()));
        for (String name : new String[]{"parametersJson", "optionsJson"}) {
            for (String bad : new String[]{"{} trailing", "[]", "{"}) {
                rejects(name, () -> MagicDeskAppFunctionService.objectArgument(document().setPropertyString(name, bad).build(), name));
            }
            rejects(name, () -> MagicDeskAppFunctionService.objectArgument(document().setPropertyString(name, "{}", "{}").build(), name));
            if (MagicDeskAppFunctionService.objectArgument(document().setPropertyString(name, "{\"n\":3}").build(), name)
                    .getInt("n") != 3) throw new AssertionError(name);
        }

        var base = new Intent("qualification").putExtra("fromUri", 13);
        var nested = new JSONObject().put("long", BigInteger.valueOf(Long.MAX_VALUE));
        var extras = new JSONObject().put("nested", nested).put("long", BigInteger.valueOf(Long.MIN_VALUE))
                .put("ints", new JSONArray().put(3).put(7));
        var request = new JSONObject().put("intentUri", base.toUri(Intent.URI_INTENT_SCHEME)).put("extras", extras);
        Intent result = AndroidIntegrationRequest.parse(request, AndroidIntegrationRequest.Kind.ACTIVITY).intent;
        if (result.getIntExtra("fromUri", 0) != 13 || result.getLongExtra("long", 0) != Long.MIN_VALUE
                || result.getBundleExtra("nested").getLong("long") != Long.MAX_VALUE
                || !Arrays.equals(result.getIntArrayExtra("ints"), new int[]{3, 7})) throw new AssertionError("Intent merge or type changed");
        for (String name : new String[]{"extras", "bounds", "categories", "flagNames"}) {
            rejects(name, () -> AndroidIntegrationRequest.parse(new JSONObject().put(name, false), AndroidIntegrationRequest.Kind.ACTIVITY));
        }
        nested.put("overflow", BigInteger.ONE.shiftLeft(63));
        rejects("overflow", () -> AndroidIntegrationRequest.parse(request, AndroidIntegrationRequest.Kind.ACTIVITY));
        var application = new AppIdentity(12, "com.example.app");
        for (String id : new String[]{"app-details", " app-details "}) {
            var details = AndroidDesktopActionCatalog.create(id, new JSONObject().put("appIdentity",
                    application.persistentKey()), "test");
            if (!application.equals(details.application) || !"app-details".equals(details.id)
                    || !"package:com.example.app".equals(details.request.intent.getDataString())) {
                throw new AssertionError("Lost app-details profile");
            }
        }
        for (String text : new String[]{"", " a "}) for (boolean sensitive : new boolean[]{true, false}) {
            var clip = AndroidContentPayload.textClip("test", text, sensitive);
            var metadata = clip.getDescription();
            boolean marked = metadata.getExtras() != null
                    && metadata.getExtras().getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE);
            if (clip.getItemCount() != 1 || !text.contentEquals(clip.getItemAt(0).getText())
                    || !metadata.hasMimeType("text/plain") || marked != sensitive) {
                throw new AssertionError("Plain-text clipboard projection changed");
            }
        }
        GeneratedContentInstrumentationChecks.verifyContentShare("<u>One &amp; two</u>");
        GeneratedContentInstrumentationChecks.verifyPickerSelection();
        if (args.length == 1) GeneratedContentInstrumentationChecks.verifyCaptureCleanup(new java.io.File(args[0]));
        System.out.println("PASS App Functions arguments, Intent extras, ranges, types, profiled app details, clipboard, sharing and picker results");
    }
}

package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

public final class MagicDeskAppFunctionContractTest {
    @Test
    public void schemasContainEveryCatalogFunctionExactlyOnce()
            throws Exception {
        final Set<String> expected = Set.of(
                MagicDeskAppFunctionCatalog.all());
        final Document v1 = parse(
                "src/main/assets/magicdesk_app_functions_v1.xml");
        final Document current = parse(
                "src/main/assets/magicdesk_app_functions.xml");

        assertEquals(expected, functionIds(v1, false));
        assertEquals(expected, functionIds(current, true));
    }

    @Test
    public void manifestRestrictsAndVersionGatesService() throws Exception {
        var service = TestManifest.component("service", ".MagicDeskAppFunctionService");
        TestManifest.assertAttribute(service, "enabled", "@bool/app_functions_available");
        TestManifest.assertAttribute(service, "exported", "true");
        TestManifest.assertAttribute(service, "permission", "android.permission.BIND_APP_FUNCTION_SERVICE");
        TestManifest.assertAttribute(TestManifest.child(service, "property", "android.app.appfunctions"),
                "value", "magicdesk_app_functions_v1.xml");
        TestManifest.assertAttribute(TestManifest.child(service, "property", "android.app.appfunctions.v2"),
                "value", "magicdesk_app_functions.xml");
        final String base = Files.readString(
                Path.of("src/main/res/values/bools.xml"),
                StandardCharsets.UTF_8);
        final String api36 = Files.readString(
                Path.of("src/main/res/values-v36/bools.xml"),
                StandardCharsets.UTF_8);

        assertTrue(base.contains(
                "name=\"app_functions_available\">false"));
        assertTrue(api36.contains(
                "name=\"app_functions_available\">true"));
    }

    @Test
    public void publicFunctionsDoNotExposeDeveloperAutomation()
            throws Exception {
        final String current = Files.readString(
                Path.of("src/main/assets/magicdesk_app_functions.xml"),
                StandardCharsets.UTF_8);

        assertFalse(current.contains("selfTest"));
        assertFalse(current.contains("sendKey"));
        assertFalse(current.contains("movePointer"));
        assertFalse(current.contains("forceStop"));
    }

    private static Document parse(final String path) throws Exception {
        final DocumentBuilderFactory factory =
                DocumentBuilderFactory.newInstance();
        factory.setFeature(
                "http://apache.org/xml/features/disallow-doctype-decl",
                true);
        return factory.newDocumentBuilder().parse(Path.of(path).toFile());
    }

    private static Set<String> functionIds(final Document document, boolean current) {
        final Set<String> values = new HashSet<>();
        final NodeList functions = document.getElementsByTagName("appfunction");
        for (int index = 0; index < functions.getLength(); index++) {
            Node function = functions.item(index);
            String id = field(function, current ? "functionId" : "function_id");
            if (current) assertEquals(id, field(function, "id"));
            assertTrue("Duplicate function " + id, values.add(id));
        }
        return values;
    }

    private static String field(Node parent, String tag) {
        String value = null;
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!tag.equals(n.getNodeName())) continue;
            assertTrue("Duplicate field " + tag, value == null);
            value = n.getTextContent().trim();
        }
        assertTrue("Missing or empty " + tag, value != null && !value.isEmpty());
        return value;
    }
}

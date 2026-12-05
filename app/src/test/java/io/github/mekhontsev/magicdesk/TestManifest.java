package io.github.mekhontsev.magicdesk;

import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import static org.junit.Assert.assertEquals;

final class TestManifest {
    private TestManifest() {}

    static org.w3c.dom.Document document() throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(Path.of("src/main/AndroidManifest.xml").toFile());
    }

    static Element application() throws Exception {
        var applications = document().getDocumentElement().getElementsByTagName("application");
        assertEquals("application declaration", 1, applications.getLength());
        return (Element) applications.item(0);
    }

    static Element component(String tag, String name) throws Exception {
        return child(application(), tag, name);
    }

    static Element child(Element parent, String tag, String name) {
        Element found = null;
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && tag.equals(element.getTagName())
                    && name.equals(attribute(element, "name"))) {
                if (found != null) throw new AssertionError("Duplicate manifest " + tag + " " + name);
                found = element;
            }
        }
        if (found == null) throw new AssertionError("Missing manifest " + tag + " " + name);
        return found;
    }

    static String attribute(Element element, String name) {
        return element.getAttributeNS("http://schemas.android.com/apk/res/android", name);
    }

    static void assertAttribute(Element element, String name, String expected) {
        assertEquals(attribute(element, "name") + ": " + name, expected, attribute(element, name));
    }
}

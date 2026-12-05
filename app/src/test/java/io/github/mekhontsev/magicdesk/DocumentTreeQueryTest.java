package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DocumentTreeQueryTest {
    @Test public void cursorIsReleasedWhenProviderFailsBeforeOrDuringRowRead() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk",
                RuntimeSourceFixture.methods("documents/DocumentTree", "query", "stat") + """
            record Uri(String value) {}
            record Item(String id) {}
            interface CursorReader<T> { T read(Cursor cursor) throws Exception; }
            static final int ENOENT=2;
            static final String[] COLUMNS={};
            static final Object cancel=null;
            static class DocumentsContract { static final String EXTRA_LOADING="loading", EXTRA_ERROR="error"; }
            static class Extras {
                boolean loading; String error;
                boolean getBoolean(String key) { return loading; }
                String getString(String key) { return error; }
            }
            static class Cursor implements AutoCloseable {
                int checks, closes;
                boolean failExtras, present=true;
                Extras extras=new Extras();
                Extras getExtras() { checks++; if (failExtras) throw new IllegalStateException("disconnected"); return extras; }
                boolean moveToFirst() { return present; }
                public void close() { closes++; }
            }
            static class Resolver {
                Cursor current;
                Cursor query(Uri uri, String[] projection, Object s, Object a, Object order, Object signal) { return current; }
            }
            final Resolver resolver=new Resolver();
            Uri uri(String id) { return new Uri(id); }
            IOException error(int errno) { return new IOException("errno " + errno); }
            Item item(Cursor cursor) { return new Item("doc"); }
            public static void verify() throws Exception {
                for (int failure=0; failure<=5; failure++) {
                    var owner=new Fixture();
                    var cursor=owner.resolver.current=new Cursor();
                    cursor.failExtras=failure==1; cursor.extras.loading=failure==2;
                    cursor.extras.error=failure==3 ? "error" : null; cursor.present=failure!=4;
                    try {
                        owner.stat(failure==5 ? "different" : "doc");
                        check(failure==0, "invalid provider reply accepted");
                    } catch (IOException | IllegalStateException expected) {
                        check(failure!=0, "valid provider rejected");
                    }
                    check(cursor.closes==1, "provider cursor retained for scenario " + failure);
                    check(cursor.checks==1, "read provider metadata more than once");
                }
            }
            """);
    }
}

package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class HostedFamilyInputTest {
    @Test public void onlyABorrowedFamilyCanBlurAndAnActiveDragDefersIt() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk",
                RuntimeSourceFixture.methods("HostedFamilyWindows", "publishFocus", "focused") + """
            boolean closed, focused = true, dependentFocused;
            Object output;
            class Surface {
                boolean held;
                boolean holdingDrag() { return held; }
                boolean hasWindowFocus() { return false; }
                int releases;
                void releaseFamilyInput() { releases++; }
                Surface content() { return this; }
            }
            class Backend {
                int blurs;
                void focus(boolean value, boolean dependent) { if (!value) blurs++; }
            }
            Surface anchor = new Surface(), view;
            Backend backend = new Backend();
            public static void verify() {
                var f = new Fixture();
                f.publishFocus();
                check(f.anchor.releases == 0 && f.backend.blurs == 0, "blur without ownership");
                f.output = new Object();
                f.anchor.held = true;
                f.publishFocus();
                check(f.anchor.releases == 0 && f.backend.blurs == 0, "lost active grab");
                f.anchor.held = false;
                f.publishFocus();
                f.publishFocus();
                check(f.anchor.releases == 1 && f.backend.blurs == 1, "deferred blur not applied once");
            }
            """);
    }

    @Test public void teardownRetiresEveryBorrowerEvenWhenProtocolCallbacksFail() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk",
                RuntimeSourceFixture.methods("HostedFamilyWindows", "release", "unmount", "focused") + """
            final List<String> events = new ArrayList<>();
            void mark(String name) { events.add(name); }
            class Anchor {
                boolean hasWindowFocus() { return false; }
                void releaseFamilyInput() { mark("keys"); }
                void focusBoundary(Runnable ignored) { mark("anchor"); }
            }
            class View {
                boolean hasWindowFocus() { return true; }
                void failure(Object ignored) { mark("failure"); }
                View content() { return this; }
                void leaveKeyboardFamily() { mark("leave"); }
                void focusBoundary(Runnable ignored) { mark("boundary"); }
                void close() { mark("view"); throw new IllegalStateException("view"); }
            }
            class Backend {
                void focus(boolean owner, boolean child) {
                    check(owner && !child, "return focus to parent");
                    check(view == null && window == null, "still exposes the closing child");
                    mark("focus");
                }
                void unmounted() { mark("unmount"); throw new IllegalStateException("unmount"); }
                void released() { mark("released"); }
            }
            class Window { void close() { mark("window"); } }
            class Output { void close() { mark("output"); } }
            final Anchor anchor = new Anchor();
            final Backend backend = new Backend();
            Output output = new Output(); View view = new View(); Window window = new Window();
            Object geometry, placement, presented;
            boolean closed, failed, enabled = true, focused, dependentFocused;
            long generation;
            void focusChanged() { mark("post"); }
            public static void verify() {
                var f = new Fixture();
                try { f.release(); throw new AssertionError("lost teardown failure"); }
                catch (IllegalStateException ex) {
                    check("unmount".equals(ex.getMessage()) && ex.getSuppressed().length == 1, "wrong primary/suppressed");
                }
                check(f.events.equals(List.of("keys","anchor","focus","unmount","failure","leave","boundary",
                        "view","window","post","output","released")), "incomplete teardown: " + f.events);
                f.events.clear(); f.release(); f.unmount();
                check(f.events.isEmpty() && f.generation == 1, "empty output performed teardown again");
            }
            """, "ResourceCleanup");
    }

    @Test public void keyboardLeaseSurvivesInternalFocusAndChildRemoval() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk",
                RuntimeSourceFixture.methods("HostedSurfaceView", "releaseKeys", "releaseHeldKeys", "releaseHeld",
                        "shareKeyboard", "leaveKeyboardFamily", "releasePointer", "releaseFamilyInput").replace("HostedSurfaceView", "Fixture") + """
            static class SparseIntArray {
                final TreeMap<Integer,Integer> values = new TreeMap<>();
                void put(int key, int scan) { values.put(key,scan); }
                void delete(int key) { values.remove(key); }
                public SparseIntArray clone() { var copy = new SparseIntArray(); copy.values.putAll(values); return copy; }
                int size() { return values.size(); }
                int keyAt(int at) { return new ArrayList<>(values.keySet()).get(at); }
                int valueAt(int at) { return new ArrayList<>(values.values()).get(at); }
                void clear() { values.clear(); }
            }
            static class Output { int releases; void key(int key, int scan, boolean down) { if (!down) releases++; } }
            static class Pointer { int releases; boolean failed; void release() {
                releases++; if (failed) throw new IllegalStateException("pointer");
            } }
            SparseIntArray keys = new SparseIntArray();
            boolean borrowedKeyboard, contentDrag;
            long keyboardGeneration;
            Runnable focusBoundary;
            Output output = new Output();
            Pointer pointerInput = new Pointer();
            static class Capture { void cancel() {} }
            Capture pointerCapture = new Capture();
            public static void verify() {
                var parent = new Fixture(); var child = new Fixture();
                parent.focusBoundary = child.focusBoundary = () -> {};
                parent.keys.put(113,29);
                child.shareKeyboard(parent);
                child.releaseKeys(); parent.releaseKeys();
                check(parent.keys.size() == 1 && child.output.releases == 0, "internal focus released Ctrl");
                child.leaveKeyboardFamily(); child.focusBoundary = null; child.releaseKeys();
                check(parent.keys.size() == 1 && child.keys.size() == 0, "child closure lost parent's key lease");
                child.shareKeyboard(parent); child.focusBoundary = () -> {};
                child.releaseFamilyInput(); parent.releaseFamilyInput();
                check(parent.keys.size() == 0 && parent.output.releases + child.output.releases == 1,
                    "leaving family must release shared keys exactly once");
                check(parent.pointerInput.releases == 1 && child.pointerInput.releases == 1, "pointer cleanup missing");
                parent.focusBoundary = null; parent.keys.put(59,42); parent.releaseKeys();
                check(parent.keys.size() == 0 && parent.output.releases == 1, "ordinary host focus behavior changed");
                parent.keys.put(60,54); parent.pointerInput.failed = true;
                try { parent.releaseFamilyInput(); throw new AssertionError("missing pointer failure"); }
                catch (IllegalStateException error) { check("pointer".equals(error.getMessage()), "wrong error"); }
                check(parent.keys.size() == 0 && parent.output.releases == 2, "pointer failure stranded held key");
            }
            """, "ResourceCleanup");
    }

    @Test public void borrowedSurfaceDetachesOnceAndLateCallbacksCannotDetachReplacement() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk",
                RuntimeSourceFixture.methods("HostedShellSurfaceView", "close", "surfaceChanged", "finishRedraws") + """
            final ArrayList<Runnable> redraws = new ArrayList<>();
            static class Sync { void markSyncReady() { } }
            Sync resizeSync;
            static class Surface { }
            static class Output {
                int detaches;
                void setSurface(Surface surface, int w, int h) { if (surface == null) detaches++; }
            }
            static class Admission { void revoke() { } }
            class Content { void release() { surfaceChanged(null,0,0); } }
            boolean closed, ownsOutput;
            Object frame;
            Surface surface;
            int surfaceWidth, surfaceHeight;
            final Output output = new Output();
            final Admission admission = new Admission();
            final Content content = new Content();
            void invalidatePresentation() { }
            void clearInput() { }
            void cancelPending(String reason) { }
            void checkThread() { }
            public static void verify() {
                var fixture = new Fixture();
                fixture.surfaceChanged(new Surface(),80,40);
                fixture.close(); fixture.close();
                check(fixture.output.detaches == 1, "borrowed Surface was not detached exactly once");
                fixture.surfaceChanged(null,0,0);
                check(fixture.output.detaches == 1, "old Surface callback detached a later borrower");
                var owned = new Fixture(); owned.ownsOutput = true; owned.close();
                check(owned.output.detaches == 0, "owned output closure is delegated to content");
            }
            """, "ResourceCleanup");
    }
}

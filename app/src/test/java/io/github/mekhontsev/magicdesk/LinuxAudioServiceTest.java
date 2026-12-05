package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class LinuxAudioServiceTest {
    @Test public void oldFocusCallbacksCannotControlReplacementPlayback() throws Exception {
        RuntimeSourceFixture.verify(RuntimeSourceFixture.nestedClass("LinuxAudioService", "Focus")
                + RuntimeSourceFixture.methods("LinuxAudioService", "abandonFocus", "focusChanged") + """
            class AudioFocusRequest {}
            class AudioManager {
                static final int AUDIOFOCUS_GAIN=1, AUDIOFOCUS_LOSS=-1, AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK=-3;
                interface OnAudioFocusChangeListener { void onAudioFocusChange(int change); }
                final List<AudioFocusRequest> abandoned = new ArrayList<>();
                void abandonAudioFocusRequest(AudioFocusRequest request) { abandoned.add(request); }
            }
            AudioFocusRequest createFocusRequest(AudioManager.OnAudioFocusChangeListener listener) {
                return new AudioFocusRequest();
            }
            final AudioManager manager = new AudioManager();
            Focus focus;
            boolean focusHeld, interrupted, ducked;
            class Engine {
                int changes;
                boolean allowed, duck;
                long[] snapshot() { return new long[]{1}; }
                void playback(boolean allowed, boolean duck) { changes++; this.allowed=allowed; this.duck=duck; }
            }
            final Engine engine = new Engine();
            public static void verify() {
                var service = new Fixture();
                var old = service.focus = service.new Focus();
                service.abandonFocus();
                var next = service.focus = service.new Focus();
                next.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
                next.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK);
                old.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
                old.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
                check(service.focus == next && service.engine.changes == 2 && service.engine.allowed
                        && service.engine.duck && !service.interrupted, "old callback affected live playback");
                next.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
                next.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
                check(service.focus == null && !service.engine.allowed && service.interrupted
                        && service.engine.changes == 3, "release did not retire focus");
                check(service.manager.abandoned.equals(List.of(old.request, next.request)),
                        "wrong Android requests abandoned");
            }
            """);
    }

    @Test public void abandonedBinderCallDoesNotOrphanPublishedLease() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk",
                RuntimeSourceFixture.methods("LinuxAudioService", "call", "await", "closeInput") + """
            final ArrayDeque<Runnable> queue = new ArrayDeque<>();
            class Control {
                boolean post(Runnable work) { return queue.add(work); }
            }
            final Control control = new Control();
            boolean publishFirst, interrupt, success;
            class CompletableFuture<T> extends java.util.concurrent.CompletableFuture<T> {
                @Override public T get(long time, TimeUnit unit)
                        throws ExecutionException, InterruptedException, TimeoutException {
                    if (publishFirst) queue.remove().run();
                    if (success) return super.get(0, unit);
                    if (interrupt) throw new InterruptedException();
                    throw new TimeoutException();
                }
            }
            public static void verify() {
                for (boolean publish : new boolean[]{false,true})
                    for (boolean interrupt : new boolean[]{false,true}) {
                        var service = new Fixture();
                        service.publishFirst = publish;
                        service.interrupt = interrupt;
                        int[] created = {0}, released = {0}, inputClosed = {0};
                        try {
                            service.call(() -> ++created[0], lease -> released[0]++, () -> inputClosed[0]++);
                            throw new AssertionError("accepted abandoned request");
                        } catch (IllegalStateException expected) {
                            check(Thread.interrupted() == interrupt, "caller interrupt state");
                        }
                        while (!service.queue.isEmpty()) service.queue.remove().run();
                        check(created[0]==(publish ? 1 : 0), "cancelled request created a lease");
                        check(released[0]==created[0], "unclaimed lease was not released");
                        check(inputClosed[0]==1, "owned input must close once");
                    }
                var normal = new Fixture();
                normal.success = normal.publishFirst = true;
                check(normal.call(() -> 42, lease -> { throw new AssertionError("discarded claimed lease"); },
                        null)==42 && normal.queue.isEmpty(), "normal ownership transfer");
            }
            """);
    }
}

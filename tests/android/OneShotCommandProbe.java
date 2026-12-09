package io.github.mekhontsev.magicdesk;

import java.util.List;
import java.util.concurrent.CountDownLatch;

/** Exercise a production ICU parser in a command that leaves a framework-like thread behind. */
public final class OneShotCommandProbe {
    public static void main(String[] args) {
        Thread worker = new Thread(() -> {
            try { new CountDownLatch(1).await(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        worker.setDaemon(false);
        worker.start();
        String excerpt = WindowGeometryReportParser.windows(
                "Window #1 Window{123 u0 example.test/.Main}:\n    taskId=7 frame={1,2,3,4}",
                List.of(new WindowGeometryReportParser.Target(7, "example.test")));
        if (!excerpt.contains("frame={1,2,3,4}")) throw new AssertionError(excerpt);
        System.out.println("PASS one-shot command and ICU window geometry");
    }
}

package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class NativeWindowBoundsReconciliationTest {
    @Test public void shortcutCanPrecedeNativeMaximizeReconciliation() throws Exception {
        verify("""
                f.sample(ordinary);
                var d = new Dispatch(f);
                f.task.bounds = new Rect(0,0,960,1016);
                d.applyRestoreShortcut(f.task);
                check(f.mRuntimeState.demotions == 1, "unobserved half snap is not a full maximize");
                f.task.bounds = display;
                d.applyRestoreShortcut(f.task);
                check(f.requests.equals(List.of(ordinary)), "lost floating bounds before native sample");
                """);
        verify("""
                f.task.bounds = work;
                new Dispatch(f).applyRestoreShortcut(f.task);
                check(f.requests.size() == 1 && f.requests.get(0).width() < work.width(),
                        "maximized first sighting needs floating fallback");
                """);
    }

    @Test public void independentMaximizeAxesKeepOneRestoreRectangle() throws Exception {
        verify("""
                work = f.workArea = new Rect(20,32,1900,1000);
                f.sample(ordinary);
                Dispatch d = new Dispatch(f);
                var horizontal = io.github.mekhontsev.magicdesk.hosted.HostedMaximization.HORIZONTAL;
                var vertical = io.github.mekhontsev.magicdesk.hosted.HostedMaximization.VERTICAL;
                var cases = List.of(Map.entry(horizontal, new Rect(20,142,1900,874)),
                        Map.entry(io.github.mekhontsev.magicdesk.hosted.HostedMaximization.BOTH, work),
                        Map.entry(vertical, new Rect(360,32,1560,1000)));
                for (var example : cases) {
                    d.setMaximized(f.task, example.getKey(), null);
                    Rect expected = example.getValue();
                    check(f.requests.get(f.requests.size()-1).equals(expected), "independent axis geometry");
                    f.sample(expected); f.complete(true); f.sample(expected);
                    check(f.state().windowRestoreBounds().equals(ordinary), "partial maximization retains restore");
                }
                d.setMaximized(f.task, io.github.mekhontsev.magicdesk.hosted.HostedMaximization.NONE, null);
                check(f.requests.get(f.requests.size()-1).equals(ordinary), "axis restoration returns original rectangle");
                """);
    }
    @Test public void clientMaximizeIsIdempotentAndRestoresOrdinaryBounds() throws Exception {
        verify("""
                f.sample(ordinary);
                Dispatch d = new Dispatch(f);
                d.setMaximized(f.task, io.github.mekhontsev.magicdesk.hosted.HostedMaximization.BOTH, null);
                check(f.requests.get(0).equals(work), "maximize did not use shared work area");
                f.sample(work); f.complete(true); f.sample(work);
                d.setMaximized(f.task, io.github.mekhontsev.magicdesk.hosted.HostedMaximization.BOTH, null);
                check(f.requests.size() == 1, "repeated maximize toggled or resized");
                check(f.state().windowRestoreBounds().equals(ordinary), "maximize overwrote ordinary geometry");
                d.setMaximized(f.task, io.github.mekhontsev.magicdesk.hosted.HostedMaximization.NONE, null);
                check(f.requests.get(1).equals(ordinary), "client restore lost original geometry");
                f.complete(true); f.sample(ordinary);
                d.setMaximized(f.task, io.github.mekhontsev.magicdesk.hosted.HostedMaximization.NONE, null);
                check(f.requests.size() == 2, "repeated restore toggled or resized");
                """);
    }
    @Test
    public void cornerHalfCornerPreservesOriginalBoundsUntilRestoreOrManualMove() throws Exception {
        verify("""
                f.sample(ordinary);
                Dispatch d = new Dispatch(f);
                for (int row : new int[]{0, -1, 0, 1}) {
                    d.snap(f.task, true, row);
                    check(f.state().hasManualImmersiveOverride(), "snap did not retain windowed preference");
                    Rect target = f.getSnappedBounds(true, row);
                    f.sample(target);
                    f.complete(true);
                    f.sample(target);
                    check(f.state().windowRestoreBounds().equals(ordinary), "snap chain lost original bounds");
                    check(f.state().lastWindowBounds().equals(ordinary), "snap became ordinary geometry");
                }
                d.applyRestoreShortcut(f.task);
                check(f.state().hasManualImmersiveOverride(), "restore did not retain windowed preference");
                check(f.requests.get(4).equals(ordinary), "restore did not use pre-snap geometry");
                f.complete(true);
                f.sample(ordinary);
                check(f.state().arrangedWindowBounds() == null, "restore left stale arrangement");
                d.snap(f.task, false, -1);
                f.complete(true);
                f.sample(f.getSnappedBounds(false, -1));
                Rect moved = new Rect(600, 85, 1500, 560);
                f.sample(moved);
                check(f.state().windowRestoreBounds() == null, "quarter snap pinned manual move");
                check(f.state().arrangedWindowBounds() == null, "manual move retained arrangement");
                check(f.requests.size() == 6, "manual move generated a correction");
                """);
    }

    @Test
    public void rapidFullscreenSnapSequenceUsesOneExitAndLatestRectangle() throws Exception {
        verify("""
                f.sample(ordinary);
                f.task.fullscreen = true;
                f.state().setFullscreenRestoreBounds(ordinary);
                Dispatch d = new Dispatch(f);
                d.snap(f.task, true, 0);
                d.snap(f.task, true, -1);
                // Android may publish freeform before its exit callback completes.
                f.task.fullscreen = false;
                d.snap(f.task, true, 0);
                d.snap(f.task, true, 1);
                check(d.exits.size() == 1, "snap chain submitted multiple fullscreen exits");
                check(f.requests.isEmpty(), "resize raced fullscreen exit");
                d.exitCallbacks.remove().onComplete(new TaskRepository.ActionResult(true, "ok"));
                Rect target = f.getSnappedBounds(true, 1);
                check(f.requests.size() == 1 && f.requests.get(0).equals(target), "latest corner was lost");
                check(f.state().pendingSnapBounds() == null, "pending snap survived completion");
                check(!f.state().isFullscreenTransition(), "fullscreen exit remained pending");
                f.complete(true);
                f.sample(target);
                check(f.state().windowRestoreBounds().equals(ordinary), "fullscreen snap lost restore bounds");
                d.applyRestoreShortcut(f.task);
                check(f.requests.get(1).equals(ordinary), "fullscreen snap did not restore original window");
                """);
    }

    @Test
    public void fullscreenSnapEndsTemporaryLayoutWithoutSubmittingAnotherResize() throws Exception {
        verify("""
                f.sample(ordinary);
                Rect tile = f.getSnappedBounds(false, 0);
                f.state().layoutOwnership().acquire(DesktopWindowLayoutController.bounds(ordinary),
                        DesktopWindowLayoutController.bounds(tile));
                f.task.fullscreen = true;
                f.state().setFullscreenRestoreBounds(tile);
                Dispatch d = new Dispatch(f);
                d.snap(f.task, true, 0);
                d.exitCallbacks.remove().onComplete(new TaskRepository.ActionResult(false, "failed"));
                check(f.state().layoutOwnership().isOwned(), "failure lost layout");
                d.snap(f.task, true, 0);
                f.task.fullscreen = false;
                f.task.bounds = f.getSnappedBounds(true, 0);
                d.exitCallbacks.remove().onComplete(new TaskRepository.ActionResult(true, "ok"));
                check(!f.state().layoutOwnership().isOwned(), "automatic layout overrode snap");
                check(f.layout.workspace(66, work, List.of(f.task), Set.of(), f.task.taskId)
                        .requireWindow(f.task.taskId).manual(), "snap still eligible for auto-tiling");
                check(f.state().windowRestoreBounds().equals(ordinary), "tile replaced floating origin");
                check(f.requests.isEmpty(), "fullscreen snap resized twice");
                """);
    }

    @Test
    public void failedOrRemovedFullscreenSnapCannotResizeAnotherTask() throws Exception {
        verify("""
                f.sample(ordinary);
                f.task.fullscreen = true;
                f.state().setFullscreenRestoreBounds(ordinary);
                Dispatch d = new Dispatch(f);
                d.snap(f.task, false, 0);
                d.snap(f.task, false, -1);
                d.exitCallbacks.remove().onComplete(new TaskRepository.ActionResult(false, "failed"));
                check(f.requests.isEmpty(), "failed exit submitted a resize");
                check(f.state().pendingSnapBounds() == null, "failed exit left pending snap");
                check(!f.state().isFullscreenTransition(), "failed exit blocks retry");
                check(f.state().fullscreenRestoreBounds().equals(ordinary), "failure erased fullscreen restore");
                d.snap(f.task, false, 1);
                check(d.exits.size() == 2, "retry was ignored");
                f.mTaskStates.states.clear();
                DesktopTaskRuntimeState replacement = f.state();
                d.exitCallbacks.remove().onComplete(new TaskRepository.ActionResult(true, "late"));
                check(f.requests.isEmpty(), "removed task resized replacement");
                check(replacement.windowRestoreBounds() == null, "removed task wrote replacement history");
                """);
    }

    @Test
    public void newestResizeSurvivesOlderCompletionAndFailureRestoresPreviousArrangement() throws Exception {
        verify("""
                f.sample(ordinary);
                Dispatch d = new Dispatch(f);
                d.snap(f.task, false, 0);
                d.snap(f.task, false, -1);
                f.complete(true);
                Rect corner = f.getSnappedBounds(false, -1);
                check(f.state().boundsTransition().targetBounds().equals(corner), "old callback cleared newer resize");
                f.complete(true);
                f.sample(corner);
                d.snap(f.task, false, 0);
                f.complete(false);
                f.sample(corner);
                check(f.state().arrangedWindowBounds().equals(corner), "failure forgot prior corner");
                check(f.state().windowRestoreBounds().equals(ordinary), "failure lost restore history");
                """);
    }

    @Test
    public void nativeMaximizeKeepsOrdinaryBoundsAndRestoreUsesThem() throws Exception {
        verify("""
                f.sample(ordinary);
                f.sample(display);
                check(f.requests.size() == 1, "native maximize needs one inset correction");
                check(f.requests.get(0).equals(work), "taskbar space must be reserved");
                f.complete(true);
                f.sample(work);
                f.sample(work);
                check(f.state().lastWindowBounds().equals(ordinary), "correction overwrote ordinary bounds");
                check(f.state().windowRestoreBounds().equals(ordinary), "restore history lost");
                Dispatch d = new Dispatch(f);
                d.applyRestoreShortcut(f.task);
                check(f.requests.get(1).equals(ordinary), "Win+Down did not restore native maximize");
                f.complete(true);
                f.sample(ordinary);
                d.applyRestoreShortcut(f.task);
                check(f.mRuntimeState.demotions == 1, "second Win+Down should demote");
                """);
    }

    @Test
    public void nativeMaximizeTogglesOnlyAfterWorkAreaWasObserved() throws Exception {
        verify("""
                f.sample(ordinary);
                f.sample(display);
                f.sample(display);
                f.complete(true);
                f.sample(display);
                f.sample(display);
                check(f.requests.size() == 1, "completion or duplicate sample toggled maximize");
                f.sample(work);
                f.sample(display);
                check(f.requests.size() == 2 && f.requests.get(1).equals(ordinary), "confirmed maximize did not restore");
                f.sample(display);
                f.complete(true);
                f.sample(display);
                f.sample(display);
                check(f.requests.size() == 2, "stale native geometry undid restore");
                f.sample(ordinary);
                f.sample(display);
                check(f.requests.size() == 3 && f.requests.get(2).equals(work), "next maximize did not expand");
                f.sample(work);
                f.complete(true);
                f.sample(display);
                check(f.requests.get(3).equals(ordinary), "observation before callback failed to arm restore");
                """);
    }

    @Test
    public void restoredOrExplicitlyMaximizedWindowUsesTheSameNativeRestore() throws Exception {
        verify("""
                f.sample(ordinary);
                Dispatch d = new Dispatch(f);
                d.setMaximized(f.task, io.github.mekhontsev.magicdesk.hosted.HostedMaximization.BOTH, null);
                f.complete(true); f.sample(work);
                f.sample(display);
                check(f.requests.get(1).equals(ordinary), "native restore lost explicit maximize history");
                f.complete(true); f.sample(ordinary);
                f.mTaskStates.states.clear();
                f.sample(work);
                Rect fallback = f.state().windowRestoreBounds();
                f.sample(display);
                check(f.requests.get(2).equals(fallback), "maximized launch cannot restore");
                """);
    }

    @Test
    public void areaChangesDoNotToggleAndManualResizeReplacesHistory() throws Exception {
        verify("""
                f.sample(ordinary); f.sample(work);
                f.workArea = new Rect(0, 0, 1920, 980);
                f.sample(display);
                check(f.requests.get(0).equals(f.workArea), "work-area change was mistaken for restore");
                f.complete(true); f.sample(f.workArea);
                f.nativeArea = new Rect(0, 0, 1920, 1100);
                f.sample(f.nativeArea);
                check(f.requests.get(1).equals(f.workArea), "stable-area change was mistaken for restore");
                f.complete(true); f.sample(f.workArea);
                Rect resized = new Rect(100, 70, 1500, 850);
                f.sample(resized); f.sample(f.nativeArea);
                check(f.requests.get(2).equals(f.workArea), "manual resize was mistaken for restore");
                f.complete(true); f.sample(f.workArea); f.sample(f.nativeArea);
                check(f.requests.get(3).equals(resized), "manual resize did not replace restore history");
                """);
    }

    @Test
    public void aWorkAreaChangeKeepsMaximizedAndSnappedWindowsInTheirArrangement() throws Exception {
        verify("""
                f.sample(ordinary); f.sample(work);
                check(ordinary.equals(f.state().windowRestoreBounds()), "fixture maximize");
                // A theme moves the taskbar to the top under the maximized window.
                f.workArea = new Rect(0, 64, 1920, 1080);
                f.sample(work);
                check(f.requests.size() == 1 && f.requests.get(0).equals(f.workArea),
                        "a maximized window kept the previous work area");
                f.complete(true); f.sample(f.workArea); f.sample(f.workArea);
                check(f.requests.size() == 1, "the followed window was resized again");
                check(ordinary.equals(f.state().windowRestoreBounds()), "following lost restore history");
                Dispatch d = new Dispatch(f);
                d.snap(f.task, true, -1);
                Rect quarter = f.getSnappedBounds(true, -1);
                f.sample(quarter); f.complete(true); f.sample(quarter);
                f.workArea = new Rect(0, 0, 1920, 1016);
                f.sample(quarter);
                Rect followed = f.getSnappedBounds(true, -1);
                check(f.requests.get(f.requests.size() - 1).equals(followed), "a snapped window lost its arrangement");
                f.complete(true); f.sample(followed);
                check(ordinary.equals(f.state().windowRestoreBounds()), "a followed snap lost restore history");
                d.applyRestoreShortcut(f.task);
                check(f.requests.get(f.requests.size() - 1).equals(ordinary), "restore did not return to the window");
                """);
    }

    @Test
    public void aWorkAreaChangeMovesOnlyWindowsThatNoLongerFit() throws Exception {
        verify("""
                Rect top = new Rect(300, 0, 1200, 700);
                f.sample(top);
                f.workArea = new Rect(0, 64, 1920, 1080);
                f.sample(top);
                Rect moved = new Rect(300, 64, 1200, 764);
                check(f.requests.size() == 1 && f.requests.get(0).equals(moved), "a covered window stayed under the bar");
                f.complete(true); f.sample(moved);
                check(f.state().windowRestoreBounds() == null, "a moved window gained restore history");
                check(moved.equals(f.state().lastWindowBounds()), "the moved window is not ordinary geometry");
                Rect inside = new Rect(300, 200, 1200, 700);
                f.sample(inside);
                f.workArea = new Rect(0, 0, 1920, 1016);
                f.sample(inside);
                Rect outside = new Rect(-200, 700, 700, 1100);
                f.sample(outside);
                f.workArea = new Rect(0, 64, 1920, 1080);
                f.sample(outside);
                // Moved together with the change: the new bounds are the user's.
                f.workArea = new Rect(0, 0, 1920, 1016);
                f.sample(new Rect(300, 600, 1200, 1050));
                check(f.requests.size() == 1, "a window that fits, was left outside or was just moved moved again");
                """);
    }

    @Test
    public void anEstimatedWorkAreaDoesNotMoveWindows() throws Exception {
        verify("""
                f.sample(ordinary); f.sample(work);
                Rect top = new Rect(300, 0, 1200, 700);
                // The shell is recreated: the estimate stands in for its work area.
                f.shellReports = false;
                f.workArea = new Rect(0, 64, 1920, 1080);
                f.sample(work);
                check(f.requests.isEmpty(), "an estimated work area resized a window");
                f.shellReports = true;
                f.workArea = work;
                f.sample(work);
                check(f.requests.isEmpty(), "the shell's unchanged work area resized a window");
                f.workArea = new Rect(0, 64, 1920, 1080);
                f.sample(work);
                check(f.requests.size() == 1 && f.requests.get(0).equals(f.workArea),
                        "the reported change was not followed");
                """);
    }

    @Test
    public void hiddenAndFullscreenWindowsFollowTheWorkAreaWhenTheyReturn() throws Exception {
        verify("""
                f.sample(ordinary); f.sample(work);
                f.task.visible = false; f.sample(work);
                f.workArea = new Rect(0, 64, 1920, 1080);
                f.sample(work);
                check(f.requests.isEmpty(), "a hidden window was resized");
                f.task.visible = true; f.sample(work);
                check(f.requests.size() == 1 && f.requests.get(0).equals(f.workArea),
                        "a shown window kept the previous work area");
                f.complete(true); f.sample(f.workArea);
                Rect followed = f.workArea;
                f.task.fullscreen = true; f.sample(display);
                f.workArea = new Rect(0, 0, 1920, 1016);
                f.sample(display);
                f.task.fullscreen = false; f.sample(followed);
                check(f.requests.size() == 2 && f.requests.get(1).equals(f.workArea),
                        "a window leaving fullscreen kept the previous work area");
                check(ordinary.equals(f.state().windowRestoreBounds()), "following lost restore history");
                """);
    }

    @Test
    public void aRestoreRectangleTheNewBarCoversMovesWithTheWindow() throws Exception {
        verify("""
                Rect top = new Rect(300, 0, 1200, 700);
                f.sample(top); f.sample(work);
                check(top.equals(f.state().windowRestoreBounds()), "fixture maximize");
                f.workArea = new Rect(0, 64, 1920, 1080);
                f.sample(work);
                f.complete(true); f.sample(f.workArea);
                Rect moved = new Rect(300, 64, 1200, 764);
                check(moved.equals(f.state().windowRestoreBounds()), "restore stayed under the bar");
                new Dispatch(f).applyRestoreShortcut(f.task);
                check(f.requests.get(f.requests.size() - 1).equals(moved), "restore returned under the bar");
                """);
    }

    @Test
    public void observationsDoNotCrossVisibilityModeOrDisplayBoundaries() throws Exception {
        verify("""
                f.sample(ordinary); f.sample(work);
                for (int boundary = 0; boundary < 4; boundary++) {
                    f.task.visible = boundary != 0;
                    f.task.fullscreen = boundary == 1;
                    f.task.displayId = boundary == 2 ? 67 : 66;
                    f.task.crossPackage = boundary == 3;
                    f.sample(work);
                    f.task.visible = true; f.task.fullscreen = false;
                    f.task.displayId = 66; f.task.crossPackage = false;
                    f.sample(display);
                    check(f.requests.get(boundary).equals(work), "stale context toggled restore");
                    f.complete(true); f.sample(work);
                }
                """);
    }

    @Test
    public void explicitResizeAndFailedCorrectionDoNotBecomeNativeToggleLoops() throws Exception {
        verify("""
                f.sample(ordinary); f.sample(work);
                f.requestBounds(f.task, display, false);
                f.complete(true); f.sample(display);
                check(f.requests.get(1).equals(work), "own resize was mistaken for restore");
                f.complete(false);
                f.sample(display); f.sample(display);
                check(f.requests.size() == 2, "failed correction retried unchanged geometry");
                f.sample(ordinary); f.sample(display);
                check(f.requests.get(2).equals(work), "fresh external change cannot retry correction");
                """);
    }

    @Test
    public void observedCommandTargetAndCompletionUseTheSameCorrectionPath() throws Exception {
        verify("""
                f.sample(ordinary); f.sample(work);
                f.requestBounds(f.task, display, false);
                f.sample(display);
                check(f.requests.size() == 2 && f.requests.get(1).equals(work), "early target observation bypassed correction");
                f.complete(true);
                check(f.state().boundsTransition() != null, "older completion cleared corrective request");
                f.sample(work); f.complete(true); f.sample(display);
                check(f.requests.get(2).equals(ordinary), "shared correction lost restore history");
                """);
    }

    @Test
    public void nativeHalfSnapFromMaximizedWindowDoesNotRestore() throws Exception {
        verify("""
                f.sample(ordinary); f.sample(work);
                f.sample(new Rect(0, 0, 960, 1080));
                check(f.requests.get(0).equals(new Rect(0, 0, 960, 1016)), "half snap became restore");
                f.complete(true); f.sample(new Rect(0, 0, 960, 1016));
                f.sample(display);
                check(f.requests.get(1).equals(work), "half-to-maximize became restore");
                f.complete(true); f.sample(work); f.sample(display);
                check(f.requests.get(2).equals(ordinary), "snap/maximize chain lost original window");
                """);
    }

    @Test
    public void captionDragAndManualResizeDoNotPinMaximizedWindow() throws Exception {
        verify("""
                f.sample(ordinary);
                f.sample(work);
                Rect dragged = new Rect(-238, 177, 1682, 1193);
                f.sample(dragged);
                f.sample(dragged);
                check(f.requests.isEmpty(), "drag was reverted");
                check(f.state().windowRestoreBounds() == null, "drag retained maximized state");
                check(f.state().lastWindowBounds().equals(dragged), "drag was not accepted");
                Rect resized = new Rect(80, 90, 980, 790);
                f.sample(resized);
                f.sample(display);
                f.complete(true);
                f.sample(work);
                check(f.state().windowRestoreBounds().equals(resized), "next maximize lost resized bounds");
                """);
    }

    @Test
    public void nativeSnapAndRepeatedCorrectionKeepTheSameRestoreHistory() throws Exception {
        verify("""
                f.sample(ordinary);
                f.sample(new Rect(0, 0, 960, 1080));
                f.complete(true);
                f.sample(new Rect(0, 0, 960, 1016));
                f.sample(new Rect(960, 0, 2000, 1080));
                check(f.requests.get(1).equals(new Rect(960, 0, 2000, 1016)), "changed horizontal bounds");
                f.complete(true);
                f.sample(new Rect(960, 0, 2000, 1016));
                f.sample(display);
                f.complete(true);
                f.sample(work);
                check(f.state().windowRestoreBounds().equals(ordinary), "snap chain overwrote restore");
                check(f.requests.size() == 3, "unexpected restore or pinning transaction");
                """);
    }

    @Test
    public void restoredMaximizedLaunchHasUsableFallbackAndPhoneInsetsRemainReserved() throws Exception {
        verify("""
                f.sample(work);
                Rect restored = f.state().windowRestoreBounds();
                check(restored.width() < work.width() && restored.height() < work.height(), "no smaller fallback");
                f.sample(work);
                check(f.state().windowRestoreBounds().equals(restored), "fallback changed during observation");
                f.nativeArea = new Rect(0, 125, 1216, 2623);
                f.workArea = new Rect(0, 125, 1216, 2454);
                f.sample(new Rect(100, 200, 1000, 1000));
                f.sample(new Rect(137, 125, 1048, 2623));
                check(f.requests.get(0).equals(new Rect(137, 125, 1048, 2454)), "phone inset reservation changed");
                """);
    }

    @Test
    public void completedResizeDoesNotWaitForeverForAnExactRectangle() throws Exception {
        verify("""
                f.sample(ordinary);
                f.rememberRestoreBounds(f.task);
                Rect snap = new Rect(0, 0, 960, 1016);
                f.requestBounds(f.task, snap, true);
                f.sample(new Rect(0, 0, 1100, 1016));
                f.complete(true);
                check(f.state().boundsTransition() == null, "constrained resize remained pending");
                f.sample(new Rect(30, 70, 1130, 900));
                check(f.state().windowRestoreBounds() == null, "drag after constrained resize ignored");
                check(f.requests.size() == 1, "constrained resize was repeated");
                """);
    }

    @Test
    public void observationBeforeCompletionDoesNotEraseLaterArrangement() throws Exception {
        verify("""
                f.sample(ordinary);
                f.sample(display);
                f.sample(work);
                f.complete(true);
                check(f.state().windowRestoreBounds().equals(ordinary), "late completion erased restore");
                f.requestBounds(f.task, ordinary, false);
                f.sample(ordinary);
                f.sample(work);
                f.complete(true);
                check(f.state().windowRestoreBounds().equals(ordinary), "old restore completion erased new maximize");
                """);
    }

    @Test
    public void failedResizeKeepsRestoreAndRemovedTaskIgnoresCompletion() throws Exception {
        verify("""
                f.sample(ordinary);
                f.sample(work);
                f.requestBounds(f.task, ordinary, false);
                f.complete(false);
                check(f.state().windowRestoreBounds().equals(ordinary), "failure erased restore");
                check(f.state().boundsTransition() == null, "failed resize remained pending");
                f.requestBounds(f.task, ordinary, false);
                f.mTaskStates.states.clear();
                DesktopTaskRuntimeState replacement = f.state();
                replacement.setWindowRestoreBounds(work);
                f.complete(true);
                check(replacement.windowRestoreBounds().equals(work), "removed task completion changed replacement");
                """);
    }

    private static void verify(final String scenario) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", "static " + RuntimeSourceFixture.nestedClass("WindowMaximization", "WindowMaximization")
                .replace("HostedMaximization", "io.github.mekhontsev.magicdesk.hosted.HostedMaximization") + """
                static class Rect {
                    int left, top, right, bottom;
                    Rect() {}
                    Rect(int l, int t, int r, int b) { left=l; top=t; right=r; bottom=b; }
                    int width() { return right-left; }
                    int height() { return bottom-top; }
                    boolean isEmpty() { return width() <= 0 || height() <= 0; }
                    public boolean equals(Object o) { return o instanceof Rect r && left==r.left && top==r.top && right==r.right && bottom==r.bottom; }
                }
                static class ActivityInfo { static final int SCREEN_ORIENTATION_UNSPECIFIED = -1; }
                static class DesktopDisplayTaskState { interface Capture { void finish(boolean success); } }
                """ + "static " + RuntimeSourceFixture.nestedClass("DesktopTaskRuntimeState", "DesktopTaskRuntimeState")
                + "static " + RuntimeSourceFixture.nestedClass("DesktopWindowLayoutController", "DesktopWindowLayoutController")
                        .replace("DesktopTaskRuntimeRegistry", "States")
                        .replace("BooleanSupplier", "java.util.function.BooleanSupplier") + """
                static class States {
                    final Map<Integer, DesktopTaskRuntimeState> states = new HashMap<>();
                    DesktopTaskRuntimeState state(int id) { return states.computeIfAbsent(id, DesktopTaskRuntimeState::new); }
                    DesktopTaskRuntimeState find(int id) { return states.get(id); }
                    boolean isCurrent(int id, DesktopTaskRuntimeState state) { return states.get(id)==state; }
                    List<DesktopTaskRuntimeState> snapshot() { return new ArrayList<>(states.values()); }
                }
                static class RuntimeState {
                    int demotions;
                    Object windowContext() { return this; }
                    int displayId() { return 66; }
                    void scheduleRefresh() {}
                    void demoteTask(int id) { demotions++; }
                    void focusTask(int id) {}
                    void placeWindow(int id, Rect bounds, boolean preserve, TaskRepository.ActionCallback callback) {
                        Fixture f = TaskRepository.owner;
                        var workspace = f.layout.workspace(66, f.workArea, List.of(f.task), Set.of(), f.task.taskId);
                        var request = WindowLayoutPolicy.Request.place(new WindowLayoutPolicy.Placement(id,
                                DesktopWindowLayoutController.bounds(bounds), preserve
                                ? WindowLayoutPolicy.Retention.ARRANGEMENT : WindowLayoutPolicy.Retention.FLOATING));
                        f.layout.execute(workspace, f.layout.plan(workspace, request), List.of(f.task), () -> true,
                                result -> { if (callback != null) callback.onComplete(result); });
                    }
                }
                static class TaskRepository {
                    static Fixture owner;
                    static class TaskEntry {
                        int taskId=50350, displayId=66;
                        boolean visible=true;
                        boolean fullscreen;
                        boolean crossPackage;
                        Rect bounds;
                        boolean isBoundedFreeform() { return !fullscreen; }
                        boolean isFullscreen() { return fullscreen; }
                        boolean isFreeform() { return !fullscreen; }
                        boolean hasCrossPackageTopActivity() { return crossPackage; }
                    }
                    record ActionResult(boolean success, String message) {}
                    interface ActionCallback { void onComplete(ActionResult result); }
                    static boolean hasExplicitBounds(Rect bounds) { return bounds != null && !bounds.isEmpty(); }
                    static void resizeTaskBounds(TaskEntry task, Rect bounds, ActionCallback callback) {
                        owner.requests.add(bounds); owner.callbacks.add(callback);
                    }
                }
                static class DesktopManagedTaskPolicy { static boolean isControllableApplicationTask(Object task) { return true; } }
                static class Handler { void post(Runnable runnable) { runnable.run(); } }
                static class Log { static void w(String tag, String message, Object... error) {} }
                static class FloatingWindowController {
                    static Rect getDefaultWindowBounds(int display) throws IOException { return new Rect(50,50,900,800); }
                }
                record DesktopWindowTransitionRequest(Rect bounds) {
                    static DesktopWindowTransitionRequest restoreFreeform(int display, int task, Rect bounds, int density, String reason) {
                        return new DesktopWindowTransitionRequest(bounds);
                    }
                }
                static class DesktopWindowTransitionProvenance {
                    static void noteDecision(TaskRepository.TaskEntry task, DesktopWindowTransitionRequest request) {}
                }
                static final String TAG = "fixture";
                final States mTaskStates = new States();
                final RuntimeState mRuntimeState = new RuntimeState();
                final Handler mHandler = new Handler();
                final DesktopWindowLayoutController layout = new DesktopWindowLayoutController(
                        mTaskStates, Runnable::run, (display, tasks, bounds, callback) ->
                            TaskRepository.resizeTaskBounds(tasks.get(0), bounds.get(0), callback),
                        new FloatingWindowLayoutPolicy());
                final List<Rect> requests = new ArrayList<>();
                final Queue<TaskRepository.ActionCallback> callbacks = new ArrayDeque<>();
                final TaskRepository.TaskEntry task = new TaskRepository.TaskEntry();
                Rect nativeArea = new Rect(0,0,1920,1080);
                Rect workArea = new Rect(0,0,1920,1016);
                Rect getNativeCaptionSnapArea() { return nativeArea; }
                Rect getTaskbarMaximizedBounds() { return workArea; }
                // Null while no Desktop shell reports a work area, as during Activity recreation.
                boolean shellReports = true;
                Rect getShellWorkArea() { return shellReports ? workArea : null; }
                DesktopTaskRuntimeState state() { return mTaskStates.state(task.taskId); }
                void sample(Rect bounds) { task.bounds=bounds; reconcile(List.of(task)); }
                void complete(boolean success) { callbacks.remove().onComplete(new TaskRepository.ActionResult(success, "fixture")); }
                static class Dispatch {
                    enum RestoreShortcutAction { RESTORE_FULLSCREEN, RESTORE_WINDOW_BOUNDS, DEMOTE }
                    final States mTaskStates;
                    final RuntimeState mRuntimeState;
                    final Fixture mNativeWindowBounds;
                    final Handler mHandler = new Handler();
                    final List<DesktopWindowTransitionRequest> exits = new ArrayList<>();
                    final Queue<TaskRepository.ActionCallback> exitCallbacks = new ArrayDeque<>();
                    Dispatch(Fixture f) { mTaskStates=f.mTaskStates; mRuntimeState=f.mRuntimeState; mNativeWindowBounds=f; }
                    void restoreFullscreenTask(TaskRepository.TaskEntry task, boolean requested) { throw new AssertionError("unexpected fullscreen restore"); }
                    int densityFor(TaskRepository.TaskEntry task) { return 0; }
                    void rememberWindowed(TaskRepository.TaskEntry task, Rect bounds, Rect work) {}
                    boolean submit(DesktopWindowTransitionRequest request, TaskRepository.ActionCallback callback) {
                        exits.add(request); exitCallbacks.add(callback); return true;
                    }
                """ + RuntimeSourceFixture.nestedClass("DesktopWindowTransitionController", "RestoreGeometry")
                + RuntimeSourceFixture.methods("DesktopWindowTransitionController",
                "applyRestoreShortcut", "classifyRestoreShortcut", "setWindowBounds", "setMaximized", "complete",
                "snap", "arrange", "submitRequired", "prepareRestore", "snapFullscreenTask", "noteManualFreeformTransition") + """
                }
                public static void verify() {
                    Fixture f = new Fixture();
                    TaskRepository.owner = f;
                    Rect ordinary = new Rect(360,142,1560,874);
                    Rect display = f.nativeArea;
                    Rect work = f.workArea;
                """ + scenario + "}\n" + RuntimeSourceFixture.methods(
                "NativeWindowBoundsController", "reconcile", "observeBounds",
                "getSnappedBounds", "snappedBounds", "restoreBoundsForShortcut",
                "rememberRestoreBounds", "occupiesHeight", "getDefaultWindowBounds",
                "correctNativeCaptionSnapBounds", "sameBounds", "rect", "requestBounds",
                "followWorkArea", "followWorkAreaBounds", "moveIntoWorkArea", "contains", "fitInside"),
                java.nio.file.Path.of("../hosted-runtime/src/main/java/io/github/mekhontsev/magicdesk/hosted/HostedMaximization.java").toAbsolutePath().toString(),
                java.nio.file.Path.of("src/main/java/io/github/mekhontsev/magicdesk/WindowLayoutPolicy.java").toAbsolutePath().toString(),
                java.nio.file.Path.of("src/main/java/io/github/mekhontsev/magicdesk/WindowLayoutSession.java").toAbsolutePath().toString(),
                java.nio.file.Path.of("src/main/java/io/github/mekhontsev/magicdesk/WindowLayoutOwnership.java").toAbsolutePath().toString(),
                java.nio.file.Path.of("src/main/java/io/github/mekhontsev/magicdesk/FloatingWindowLayoutPolicy.java").toAbsolutePath().toString());
    }
}

package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DisplayViewerOutputTest {
    @Test public void fallbackRequiresPlacementEvidenceAndLivePresentationEndpoints() throws Exception {
        RuntimeSourceFixture.verify("""
            static class Context {
                Context getApplicationContext() { return this; }
                DisplayManager getSystemService(Class<?> c) { return new DisplayManager(); }
            }
            static class Display {
                boolean valid=true;
                int getDisplayId() { return 3; }
                boolean isValid() { return valid; }
            }
            static class DisplayManager {
                static final String DISPLAY_CATEGORY_PRESENTATION="presentation";
                static Display[] candidates={new Display()};
                Display[] getDisplays(String category) { return candidates; }
            }
            static class DesktopDisplayInfo {
                int id; String uniqueId; boolean builtIn, denied;
                DesktopDisplayInfo(int i) { id=i; uniqueId="u"+i; }
                boolean isBuiltIn() { return builtIn; }
                void requirePresentationOutput(DesktopDisplayInfo o) {
                    if (denied) throw new IllegalArgumentException("insecure output");
                }
            }
            static class DisplayPresentations {
                static class Session {
                    boolean closed, presentationWindow, outputAttachment=true, fullscreen=true;
                    Object listener; Throwable failure;
                    DesktopDisplayInfo output=new DesktopDisplayInfo(3), source=new DesktopDisplayInfo(8);
                }
                static void failed(Session s,Throwable e) { s.failure=e; }
                static void detach(Session s) { s.closed=true; }
            }
            static class DesktopDisplayCatalog {
                static DisplayPresentations.Session s;
                static DesktopDisplayInfo[] read() {
                    var output=new DesktopDisplayInfo(3);
                    return new DesktopDisplayInfo[]{output,s.source};
                }
            """ + RuntimeSourceFixture.methods("DesktopDisplayCatalog", "require") + """
            }
            static class TaskCommandQueue { static void execute(Runnable r) { r.run(); } }
            static class Queue {
                List<Runnable> work=new ArrayList<>();
                void post(Runnable r) { work.add(r); }
                void drain() { for (var job:work) job.run(); work.clear(); }
            }
            static final Queue MAIN=new Queue();
            static class DisplayViewerOutput {
                static int opens;
                DisplayViewerOutput(Context c, Display d, DisplayPresentations.Session s) {}
                void open() { opens++; }
            }
            static DisplayPresentations.Session session() {
                var s=new DisplayPresentations.Session(); DesktopDisplayCatalog.s=s; return s;
            }
            public static void verify() {
                Context c=new Context();
                var denied=new DisplayActivityDeniedException("denied");
                for (int i=0;i<7;i++) {
                    var s=session();
                    switch(i) {
                        case 0 -> s.outputAttachment=false;
                        case 1 -> s.fullscreen=false;
                        case 2 -> s.output.builtIn=true;
                        case 3 -> s.output.uniqueId="replaced";
                        case 4 -> s.source.denied=true;
                        case 5 -> DisplayManager.candidates=new Display[0];
                    }
                    onLaunchFailure(c,s,i==6?new IOException("lost binder"):denied);
                    MAIN.drain();
                    check(s.closed && s.failure!=null && DisplayViewerOutput.opens==0,"unexpected fallback "+i);
                    DisplayManager.candidates=new Display[]{new Display()};
                }
                var closing=session(); misplaced(c,closing); closing.closed=true; MAIN.drain();
                check(DisplayViewerOutput.opens==0,"late fallback resurrected detached binding");
                var rebound=session(); misplaced(c,rebound); rebound.source=new DesktopDisplayInfo(11); MAIN.drain();
                check(rebound.closed && DisplayViewerOutput.opens==0,"fallback exposed an unverified source");
                var gone=session(); misplaced(c,gone); DisplayManager.candidates[0].valid=false; MAIN.drain();
                check(gone.closed && DisplayViewerOutput.opens==0,"removed output admitted");
                DisplayManager.candidates[0].valid=true;
                var s=session(); onLaunchFailure(c,s,denied); misplaced(c,s); MAIN.drain();
                check(s.presentationWindow && !s.closed && DisplayViewerOutput.opens==1,"duplicate fallback");
                var redirected=session(); misplaced(c,redirected); MAIN.drain();
                check(redirected.presentationWindow && DisplayViewerOutput.opens==2,"redirection not recovered");
            }
            """ + "static " + RuntimeSourceFixture.nestedClass("DisplayActivityDeniedException", "DisplayActivityDeniedException")
                + RuntimeSourceFixture.methods("DisplayViewerOutput", "recover", "misplaced", "onLaunchFailure",
                        "reject", "postFailure"));
    }
}

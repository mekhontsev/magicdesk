package io.github.mekhontsev.magicdesk;

import org.junit.Test;

import static org.junit.Assert.*;

public final class TaskbarOverflowControllerTest {
    @Test public void geometryAndFocusDoNotReplaceTheButtonButAChangedIdentityDoes() throws Exception {
        RuntimeSourceFixture.verify("""
                record Task(int taskId,int userId,int displayId,String packageName,int left,boolean active){}
                static class TaskbarOverflowController { record Entry(Object app, Task task) {} }
                public static void verify(){
                    Object app = new Object();
                    var first = new TaskbarOverflowController.Entry(app, new Task(5,10,2,"app",0,false));
                    var moved = new Task(5,10,2,"app",90,true);
                    check(samePin(first,new TaskbarOverflowController.Entry(app,moved)), "geometry rebuilt");
                    check(!samePin(first,new TaskbarOverflowController.Entry(new Object(),moved)), "catalog replaced");
                    check(!samePin(first,new TaskbarOverflowController.Entry(app,null)), "closed");
                    for(var changed:List.of(new Task(6,10,2,"app",0,false),new Task(5,11,2,"app",0,false),
                            new Task(5,10,3,"app",0,false),new Task(5,10,2,"other",0,false))) {
                        check(!samePin(first,new TaskbarOverflowController.Entry(app,changed)), "identity");
                    }
                }
                """ + RuntimeSourceFixture.methods("TaskbarController","samePin"));
    }

    @Test public void refreshKeepsOpenMenuAndReleaseClosesOnlyItsOwnPanel() throws Exception {
        RuntimeSourceFixture.verify("""
                static class Entry { }
                static class Panel { }
                static class DesktopPanelWindowController {
                    Panel requested;
                    int hides; boolean failHide;
                    boolean isRequested(Panel panel) { return panel != null && requested == panel; }
                    void hide(Panel panel) {
                        check(requested == panel, "wrong panel hidden"); requested = null; hides++;
                        if(failHide)throw new IllegalStateException("panel detached");
                    }
                }
                static class Activity {
                    DesktopPanelWindowController panels = new DesktopPanelWindowController();
                    DesktopPanelWindowController panels() { return panels; }
                }
                final Activity mActivity = new Activity();
                final List<Entry> mItems = new ArrayList<>();
                Panel mPanel = new Panel(), mList = new Panel();
                public static void verify() {
                    Fixture f = new Fixture(), otherDisplay = new Fixture();
                    Entry first = new Entry(), refreshed = new Entry();
                    f.setItems(List.of(first));
                    List<Entry> shown = List.copyOf(f.mItems);
                    f.mActivity.panels.requested = f.mPanel;
                    otherDisplay.mActivity.panels.requested = otherDisplay.mPanel;
                    f.setItems(List.of(refreshed));
                    check(f.mActivity.panels.isRequested(f.mPanel), "task refresh dismissed open/pending menu");
                    check(f.mActivity.panels.hides == 0, "refresh toggled panel visibility");
                    check(f.mItems.equals(List.of(refreshed)), "next menu has stale entries");
                    check(shown.equals(List.of(first)), "open menu snapshot was rewritten");
                    check(otherDisplay.mActivity.panels.isRequested(otherDisplay.mPanel), "another display affected");
                    f.setItems(List.of());
                    check(f.mActivity.panels.hides == 1, "empty overflow kept obsolete panel");
                    f.setItems(List.of());
                    check(f.mActivity.panels.hides == 1, "hidden menu dismissed twice");
                    f.setItems(List.of(first));
                    check(f.mActivity.panels.requested == null, "refresh reopened menu");
                    Panel anotherPanel = new Panel();
                    f.mActivity.panels.requested = anotherPanel;
                    f.setItems(List.of());
                    check(f.mActivity.panels.requested == anotherPanel, "clearing overflow dismissed another panel");
                    f.mActivity.panels.requested = f.mPanel;
                    f.setItems(List.of(first));
                    f.release();
                    check(f.mActivity.panels.requested == null && f.mPanel == null && f.mList == null,
                            "release retained panel");
                    check(f.mItems.isEmpty(), "release retained entries");
                    otherDisplay.setItems(List.of(first));
                    otherDisplay.mActivity.panels.failHide=true;
                    try{otherDisplay.release();throw new AssertionError("hide failure lost");}
                    catch(IllegalStateException expected){}
                    check(otherDisplay.mItems.isEmpty() && otherDisplay.mPanel==null && otherDisplay.mList==null,
                            "failed hide retained a dead panel");
                }
                """ + RuntimeSourceFixture.methods("TaskbarOverflowController", "setItems", "hide", "release"));
    }

    @Test public void rebuildingButtonHasNoPanelLifecycleSideEffects() throws Exception {
        final String button = RuntimeSourceFixture.methods("TaskbarOverflowController", "createButton");
        assertFalse(button.contains("clear()"));
        assertFalse(button.contains("hide()"));
        assertFalse(button.contains("populate()"));
        final String render = RuntimeSourceFixture.methods("TaskbarController", "renderPins");
        assertTrue(render.contains("mOverflow.setItems(items.subList(visibleCount, items.size()))"));
        assertFalse(render.contains("mOverflow.clear()"));
        assertFalse(render.contains("mOverflow.release()"));
    }

    @Test public void appearanceRefreshPublishesItemsOnlyAfterAllRowsHaveChildren() throws Exception {
        String panel = RuntimeSourceFixture.nestedClass("TaskbarController", "PanelView");
        assertFalse("a change in pin count reallocates every panel, including incomplete rows",
                panel.contains("renderPins("));
        String appearance = RuntimeSourceFixture.topLevelMethods("TaskbarController", "applyAppearance");
        int update = appearance.indexOf("panel.update(definition)");
        int render = appearance.indexOf("renderPins(");
        assertTrue(update >= 0 && render > update && render == appearance.lastIndexOf("renderPins("));
    }

    @Test public void taskOrderRetainsPositionsButNotOldSnapshots() throws Exception {
        RuntimeSourceFixture.verify("""
                static class TaskRepository {record TaskEntry(int taskId, boolean listed) {}}
                record Snapshot(List<TaskRepository.TaskEntry> tasks){}
                Snapshot snapshot;
                Fixture mActivity=this;
                Snapshot getTaskSnapshot(){return snapshot;}
                boolean isTaskbarTask(TaskRepository.TaskEntry t){return t.listed;}
                final LinkedHashMap<Integer,TaskRepository.TaskEntry> mOrderedTasks=new LinkedHashMap<>();
                public static void verify(){
                    Fixture f=new Fixture();
                    var a=new TaskRepository.TaskEntry(1,true);
                    var b=new TaskRepository.TaskEntry(2,true);
                    var nextB=new TaskRepository.TaskEntry(2,true);
                    var hiddenA=new TaskRepository.TaskEntry(1,false);
                    var c=new TaskRepository.TaskEntry(3,true);
                    f.snapshot=new Snapshot(List.of(a,b));
                    var first=f.getOrderedTaskbarTasks();
                    f.snapshot=new Snapshot(List.of(c,nextB,a));
                    var next=f.getOrderedTaskbarTasks();
                    check(first.equals(List.of(a,b)) && next.equals(List.of(a,nextB,c)) && next.get(1)==nextB,
                        "refresh reordered tasks, retained stale details or mutated the previous snapshot");
                    f.snapshot=new Snapshot(List.of(c,hiddenA));
                    check(f.getOrderedTaskbarTasks().equals(List.of(c)), "filtered or closed task retained");
                    f.snapshot=new Snapshot(List.of(a,c));
                    check(f.getOrderedTaskbarTasks().equals(List.of(c,a)), "returning task kept a dead position");
                }
                """ + RuntimeSourceFixture.topLevelMethods("TaskbarController", "getOrderedTaskbarTasks"));
    }
}

package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopMenuNavigatorTest {
    @Test public void acceptedKeyboardRequestDoesNotDependOnPhysicalWindowAttachment() throws Exception {
        RuntimeSourceFixture.verify("""
                static class View {}
                final View mVisiblePanel=new View(), mChildPanel=new View();
                boolean mVisibleRequested=true, mVisibleFocusable=true, mVisibleAdded;
                boolean mChildRequested, mChildFocusable, mChildAdded;
                public static void verify() {
                    var f=new Fixture();
                    check(f.requestsKeyboardFor(f.mVisiblePanel),"accepted owner not yet attached lost keyboard navigation");
                    f.mVisibleAdded=true; f.mChildRequested=true; f.mChildFocusable=false;
                    check(!f.requestsKeyboardFor(f.mChildPanel) && !f.requestsKeyboardFor(f.mVisiblePanel),
                            "inert pending child inherited owner's keyboard");
                    f.mChildFocusable=true;
                    check(f.requestsKeyboardFor(f.mChildPanel) && !f.requestsKeyboardFor(f.mVisiblePanel),
                            "keyboard granted to a different panel");
                }
                """ + RuntimeSourceFixture.methods("DesktopPanelWindowController","requestsKeyboardFor"));
    }

    @Test public void replacedMenuCannotTakeFocusOrActOnNewBackTarget() throws Exception {
        verify("""
                var firstMenu = new ViewGroup(); var old = firstMenu.add(new View());
                nav.prepare(null); nav.activate(firstMenu);
                var oldListener = old.key;
                var nextMenu = new ViewGroup(); var next = nextMenu.add(new View());
                nav.prepare(() -> actions[0]++); nav.activate(nextMenu);
                drain();
                check(old.focus == 0 && next.focus == 1, "obsolete initial focus delivered");
                check(!oldListener.onKey(old, KeyEvent.KEYCODE_BACK, down) && actions[0] == 0,
                        "old listener dismissed a different menu");
                """);
    }

    @Test public void firstFocusAndTraversalUseOnlyCurrentDisplayedDescendants() throws Exception {
        verify("""
                var root = new ViewGroup(); var hidden = root.add(new ViewGroup());
                hidden.visibility = View.GONE; var hiddenRow = hidden.add(new View());
                var moved = root.add(new View()); var available = root.add(new View());
                var other = new ViewGroup();
                nav.prepare(null); nav.prefer(moved); nav.activate(root);
                root.children.remove(moved); other.add(moved);
                drain();
                check(available.focus == 1 && hiddenRow.focus == 0 && moved.focus == 0,
                        "focused moved or hidden menu item");
                check(!moved.key.onKey(moved, KeyEvent.KEYCODE_ENTER, down) && moved.clicks == 0,
                        "reparented row handled input for old menu");
                available.key.onKey(available, KeyEvent.KEYCODE_DPAD_DOWN, down);
                check(available.focus == 2, "wrap targeted unavailable row");
                nav.prepare(null); nav.activate(root); root.visibility = View.GONE; drain();
                check(available.focus == 2, "hidden menu stole focus");
                """);
    }

    @Test public void firstFocusDoesNotUndoAnEarlierNavigationKey() throws Exception {
        verify("""
                var root = new ViewGroup(); var first = root.add(new View()); var second = root.add(new View());
                nav.prepare(null); nav.activate(root);
                check(first.key.onKey(first, KeyEvent.KEYCODE_DPAD_DOWN, down), "arrow not handled");
                drain();
                check(first.focus == 0 && second.focus == 1, "initial focus undid keyboard navigation");
                """);
    }

    @Test public void reactivatedRootKeepsOnlyLatestKeysIncludingBackAndSubmenu() throws Exception {
        verify("""
                var root=new ViewGroup(); var row=root.add(new View()); var next=root.add(new View());
                nav.prepare(null); nav.activate(root); var retired=row.key;
                nav.prepare(()->actions[0]+=2); nav.markSubmenu(next); nav.activate(root);
                check(!retired.onKey(row, KeyEvent.KEYCODE_ENTER, down), "superseded listener accepted");
                drain(); check(row.focus==1,"duplicate initial focus for reused row");
                row.key.onKey(row,KeyEvent.KEYCODE_DPAD_UP,down);
                check(next.focus==1,"up did not wrap");
                next.key.onKey(next,KeyEvent.KEYCODE_DPAD_RIGHT,new KeyEvent(1));
                check(next.clicks==0,"release activated submenu");
                next.key.onKey(next,KeyEvent.KEYCODE_DPAD_RIGHT,down);
                next.key.onKey(next,KeyEvent.KEYCODE_ESCAPE,down);
                check(next.clicks==1 && actions[0]==2,"submenu or Back action lost");
                """);
    }

    private static void verify(String scenario) throws Exception {
        RuntimeSourceFixture.verify(STUBS + "\nstatic " + RuntimeSourceFixture.nestedClass(
                "DesktopMenuNavigator", "DesktopMenuNavigator") + "\npublic static void verify(){\n"
                + "int[] actions={0}; var nav=new DesktopMenuNavigator(()->actions[0]++); var down=new KeyEvent();\n"
                + scenario + "\n}");
    }

    private static final String STUBS = """
            static final ArrayDeque<Runnable> queue = new ArrayDeque<>();
            static void drain() { while (!queue.isEmpty()) queue.remove().run(); }
            static class KeyEvent {
                static final int ACTION_DOWN=0, KEYCODE_DPAD_DOWN=1, KEYCODE_DPAD_UP=2, KEYCODE_DPAD_LEFT=3,
                    KEYCODE_DPAD_RIGHT=4, KEYCODE_DPAD_CENTER=5, KEYCODE_ENTER=6, KEYCODE_NUMPAD_ENTER=7,
                    KEYCODE_TAB=8, KEYCODE_ESCAPE=9, KEYCODE_BACK=10;
                int action; KeyEvent(){} KeyEvent(int action){this.action=action;}
                int getAction(){return action;} boolean isShiftPressed(){return false;}
            }
            static class View {
                interface OnKeyListener { boolean onKey(View v,int code,KeyEvent e); }
                static final int VISIBLE=0, GONE=8;
                OnKeyListener key; Object parent; int visibility, focus, clicks;
                void setOnKeyListener(OnKeyListener k){key=k;}
                int getVisibility(){return visibility;} boolean isEnabled(){return true;}
                boolean isClickable(){return !(this instanceof ViewGroup);} boolean isFocusable(){return isClickable();}
                boolean isShown(){return visibility==VISIBLE && (!(parent instanceof View p) || p.isShown());}
                Object getParent(){return parent;}
                boolean post(Runnable r){return queue.add(r);}
                boolean requestFocusFromTouch(){focus++;return true;}
                boolean performClick(){clicks++;return true;}
            }
            static class ViewGroup extends View {
                List<View> children = new ArrayList<>();
                <T extends View> T add(T v){children.add(v);v.parent=this;return v;}
                int getChildCount(){return children.size();} View getChildAt(int n){return children.get(n);}
            }
            """;
}

package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class UiControlStyleTest {
    private static void verify(final String body) throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static final UiColor TRANSPARENT=UiColor.TRANSPARENT, TEXT=UiColor.TEXT, MUTED=UiColor.MUTED,
                    SURFACE=UiColor.SURFACE, SURFACE_HIGH=UiColor.SURFACE_HIGH, ACCENT_CONTAINER=UiColor.ACCENT_CONTAINER,
                    ACCENT=UiColor.ACCENT, DANGER=UiColor.DANGER, ATTENTION=UiColor.ATTENTION, SUCCESS=UiColor.SUCCESS;
                static class android {
                    static class R { static class attr {
                        static final int state_enabled=1,state_pressed=2,state_focused=3,state_checked=4,state_selected=5,state_hovered=6;
                    } }
                    static class widget { static class Switch extends TextView {
                        ColorStateList thumb,track;
                        void setThumbTintList(ColorStateList colors) { thumb=colors; }
                        void setTrackTintList(ColorStateList colors) { track=colors; }
                    } }
                }
                record ColorStateList(int[][] states,int[] colors) {}
                static class Metrics { float density=2; }
                static class Resources { Metrics metrics=new Metrics(); Metrics getDisplayMetrics() { return metrics; } }
                static class GradientDrawable {
                    int color,width,outline; float radius;
                    void setColor(int value) { color=value; }
                    void setCornerRadius(float value) { radius=value; }
                    void setStroke(int value,int color) { width=value; outline=color; }
                }
                static class StateListDrawable {
                    List<GradientDrawable> paints=new ArrayList<>();
                    void addState(int[] state,GradientDrawable paint) { paints.add(paint); }
                    void setEnterFadeDuration(int value) {} void setExitFadeDuration(int value) {}
                }
                static class View {
                    final Resources resources=new Resources();
                    int left=7,top=5,right=9,bottom=6,minimum=42;
                    boolean attached;
                    StateListDrawable background;
                    Resources getResources() { return resources; }
                    boolean isAttachedToWindow() { return attached; }
                    StateListDrawable getBackground() { return background; }
                    void setBackground(StateListDrawable value) { background=value; }
                    int getPaddingLeft() { return left; } int getPaddingTop() { return top; }
                    int getPaddingRight() { return right; } int getPaddingBottom() { return bottom; }
                    int getMinimumHeight() { return minimum; }
                    void setMinimumHeight(int value) { minimum=value; }
                    void setPadding(int l,int t,int r,int b) { left=l;top=t;right=r;bottom=b; }
                }
                static class TextView extends View {
                    int minHeight=40,selection=3; String text="unchanged search";
                    ColorStateList colors,compound;
                    int getMinHeight() { return minHeight; } void setMinHeight(int value) { minHeight=value; }
                    void setTextColor(ColorStateList value) { colors=value; }
                    void setCompoundDrawableTintList(ColorStateList value) { compound=value; }
                }
                static class ImageView extends View { ColorStateList colors; void setImageTintList(ColorStateList value) { colors=value; } }
                static class UiAppearance {
                """ + RuntimeSourceFixture.methods("UiAppearance", "states")
                        + RuntimeSourceFixture.nestedClass("UiAppearance", "Corner") + """
                }
                """ + body + RuntimeSourceFixture.nestedClass("UiControlStyle", "UiControlStyle")
                        .replace("final class UiControlStyle", "static final class UiControlStyle"),
                "ShellAppearance", "ShellControls", "ShellComposition", "ShellPanel", "ShellMotion", "ShellResources", "ShellDockEffect", "ShellWindowFrame", "UiColor");
    }

    @Test public void liveStylesRetainStateDrawablesAndRestoreHostMetrics() throws Exception {
        verify("""
                public static void verify() {
                    var base=ShellAppearance.defaults();
                    var paint=new ShellControls.Paint(UiColor.ACCENT,UiColor.ON_ACCENT,UiColor.TRANSPARENT,UiColor.TEXT,0,1);
                    var style=new ShellControls.Style(ShellControls.Shape.CAPSULE,8f,2f,10,4,48,16f,600,paint,Map.of());
                    var themed=base.withControls(new ShellControls(Map.of(ShellControls.Role.SEARCH_FIELD,style)));
                    var view=new TextView();
                    var control=new UiControlStyle(ShellControls.Role.SEARCH_FIELD,UiColor.ACCENT,false);
                    control.apply(view,themed,UiColor.TEXT);
                    check(view.left==7 && view.minimum==42,"captured partially configured construction metrics");
                    view.attached=true;
                    control.apply(view,themed,UiColor.TEXT);
                    check(view.left==20 && view.right==20 && view.top==8 && view.minimum==96 && view.minHeight==96,"metrics not applied");
                    var background=view.background;
                    check(background.paints.size()==7,"missing state/checked mapping");
                    check(background.paints.stream().allMatch(p->p.radius==10000),"state changes geometry");
                    check(view.colors.colors()[6]==base.palette().color(UiColor.ON_ACCENT),"paired content color missing");
                    check(background.paints.get(2).width==0,"search focus is ringed");
                    check(background.paints.get(2).color!=background.paints.get(6).color,"search focus is invisible");
                    control.apply(view,base,UiColor.TEXT);
                    check(view.background==background,"replaced retained drawable");
                    check(view.left==7 && view.top==5 && view.right==9 && view.bottom==6,"cancel lost baseline padding");
                    check(view.minimum==42 && view.minHeight==40,"cancel lost minimum size");
                    check(view.text.equals("unchanged search") && view.selection==3,"changed input contents");
                    control.setBaselinePadding(11,12,13,14);
                    control.apply(view,themed,UiColor.TEXT);
                    check(view.left==20 && view.top==8,"host metrics override explicit theme");
                    control.apply(view,base,UiColor.TEXT);
                    check(view.left==11 && view.top==12 && view.right==13 && view.bottom==14,"live host metrics lost on cancellation");
                    var panel=new UiControlStyle(ShellControls.Role.PANEL_BUTTON,UiColor.ACCENT,false);
                    var button=new TextView(); button.attached=true; panel.apply(button,base,UiColor.ACCENT);
                    check(button.background.paints.get(6).color==0,"idle panel button is not transparent");
                    check(button.background.paints.get(6).width==0,"idle panel button has outline");
                    check(button.colors.colors()[6]==base.palette().color(UiColor.ACCENT),"lost host status color");
                    panel.apply(button,base,UiColor.TEXT);
                    check(button.colors.colors()[6]==base.palette().color(UiColor.TEXT),"status color did not update");
                    var toggle=new android.widget.Switch();
                    new UiControlStyle(ShellControls.Role.SWITCH,UiColor.ACCENT,false).apply(toggle,base,UiColor.TEXT);
                    check(toggle.background==null && toggle.thumb!=null && toggle.track!=null,"replaced platform switch");
                    check(toggle.thumb.colors()[3]==base.palette().color(UiColor.ACCENT),"checked switch lost accent");
                    for (String preset : List.of("light","dark","contrast")) {
                        var theme=ShellAppearance.preset(preset);
                        int disabled=ShellControls.disabledContent(theme.palette());
                        check(disabled>>>24==97,"disabled content is not visibly dimmed");
                        for (var role : ShellControls.Role.values()) {
                            if (role==ShellControls.Role.SWITCH) continue;
                            new UiControlStyle(role,UiColor.ACCENT,false).apply(button,theme,UiColor.TEXT);
                            check(button.colors.colors()[0]==disabled,"disabled text disagrees for "+role);
                            check(button.compound==button.colors,"compound icon has different states");
                            var image=new ImageView();
                            new UiControlStyle(role,UiColor.ACCENT,false).apply(image,theme,UiColor.TEXT);
                            check(image.colors.colors()[0]==disabled,"disabled image disagrees for "+role);
                        }
                        new UiControlStyle(ShellControls.Role.SWITCH,UiColor.ACCENT,false).apply(toggle,theme,UiColor.TEXT);
                        check(toggle.thumb.colors()[0]==disabled && toggle.colors.colors()[0]==disabled,"disabled switch label and thumb disagree");
                        check(toggle.colors.colors()[1]==theme.palette().color(UiColor.TEXT),"switch label lost enabled content color");
                    }
                }
                """);
    }

    @Test public void aHostSurfaceColorsEveryStateOfItsControls() throws Exception {
        verify("""
                public static void verify() {
                    var base=ShellAppearance.defaults();
                    // Panel buttons styled as Material styles them: text content, selected on the accent.
                    var normal=new ShellControls.Paint(UiColor.TRANSPARENT,UiColor.TEXT,UiColor.TRANSPARENT,UiColor.TRANSPARENT,0,1);
                    var selected=new ShellControls.Paint(UiColor.ACCENT_CONTAINER,UiColor.ON_ACCENT_CONTAINER,
                            UiColor.TRANSPARENT,UiColor.TRANSPARENT,0,1);
                    var style=new ShellControls.Style(null,8f,null,null,null,null,null,null,normal,
                            Map.of(ShellControls.State.SELECTED,selected));
                    var themed=base.withControls(new ShellControls(Map.of(ShellControls.Role.PANEL_BUTTON,style)));
                    for (var theme : List.of(base,themed)) {
                        var plain=new ImageView(); plain.attached=true;
                        new UiControlStyle(ShellControls.Role.PANEL_BUTTON,UiColor.ACCENT,false).apply(plain,theme,UiColor.TEXT);
                        var image=new ImageView(); image.attached=true;
                        var control=new UiControlStyle(ShellControls.Role.PANEL_BUTTON,UiColor.ACCENT,false);
                        control.setHostContent(UiColor.MUTED);
                        control.apply(image,theme,UiColor.TEXT);
                        int muted=theme.palette().color(UiColor.MUTED);
                        for (int i=1;i<7;i++) check(image.colors.colors()[i]==muted,"state "+i+" kept the theme content");
                        int disabled=image.colors.colors()[0];
                        check((disabled&0xffffff)==(muted&0xffffff) && disabled>>>24<muted>>>24,
                                "disabled content is not the dimmed host content");
                        for (int i=0;i<7;i++) {
                            check(image.background.paints.get(i).color==plain.background.paints.get(i).color,"host content changed fill "+i);
                        }
                        control.setHostContent(null);
                        control.apply(image,theme,UiColor.TEXT);
                        check(image.colors.colors()[6]==theme.palette().color(UiColor.TEXT),"theme content not restored");
                    }
                }
                """);
    }

    @Test public void buttonsAreFilledBlocksAndEdgesMarkOnlyFocusAndSelection() throws Exception {
        verify("""
                static final int NORMAL=6,FOCUSED=2,SELECTED=3,HOVER=5;
                static TextView button(ShellControls.Role role,UiColor accent,ShellAppearance theme) {
                    var view=new TextView(); view.attached=true;
                    new UiControlStyle(role,accent,false).apply(view,theme,UiColor.TEXT);
                    return view;
                }
                public static void verify() {
                    var base=ShellAppearance.defaults();
                    for (UiColor accent : List.of(UiColor.ACCENT,UiColor.DANGER,UiColor.SURFACE,UiColor.TRANSPARENT)) {
                        var view=button(ShellControls.Role.ACTION_BUTTON,accent,base);
                        var paints=view.background.paints;
                        check(paints.get(NORMAL).width==0 && paints.get(HOVER).width==0,"action button outlined by "+accent);
                        check(paints.get(NORMAL).color==base.palette().color(UiColor.SURFACE),"action button is not a block");
                        check(paints.get(FOCUSED).width==2 && paints.get(SELECTED).width==2,"focus or selection lost its edge");
                        UiColor label=accent==UiColor.ACCENT || accent==UiColor.DANGER ? accent : UiColor.TEXT;
                        check(view.colors.colors()[NORMAL]==base.palette().color(label),"emphasis did not move to the label: "+accent);
                        check(paints.get(NORMAL).radius==16,"action button left the small corner");
                    }
                    var search=button(ShellControls.Role.SEARCH_FIELD,UiColor.ACCENT,base).background.paints;
                    check(search.get(FOCUSED).width==0,"default search focus is ringed");
                    check(search.get(FOCUSED).color!=search.get(NORMAL).color,"search focus is invisible");
                    check(button(ShellControls.Role.APP_TILE,UiColor.ACCENT,base).background.paints.get(NORMAL).radius==24,
                            "app tile left the medium corner");
                    var scaled=base.withShape(new ShellAppearance.Shape(0.5f,1));
                    check(button(ShellControls.Role.ACTION_BUTTON,UiColor.ACCENT,scaled).background.paints.get(NORMAL).radius==8,
                            "theme radius scale ignored");
                    var paint=new ShellControls.Paint(UiColor.SURFACE,UiColor.TEXT,UiColor.TRANSPARENT,UiColor.TEXT,0,1);
                    var style=new ShellControls.Style(null,null,null,null,null,null,null,null,paint,Map.of());
                    for (var role : List.of(ShellControls.Role.ACTION_BUTTON,ShellControls.Role.SEARCH_FIELD)) {
                        var themed=base.withControls(new ShellControls(Map.of(role,style)));
                        var paints=button(role,UiColor.DANGER,themed).background.paints;
                        boolean field=role==ShellControls.Role.SEARCH_FIELD;
                        check(paints.get(NORMAL).width==0,"themed "+role+" gained an outline");
                        check((paints.get(FOCUSED).width==0)==field,"themed focus edge wrong for "+role);
                        check(paints.get(FOCUSED).color!=paints.get(NORMAL).color,"themed focus invisible for "+role);
                    }
                }
                """);
    }
}

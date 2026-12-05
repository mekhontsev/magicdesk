package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class UiAppearanceTypographyTest {
    @Test public void bundledFacesPreserveHostSlantAndRespectExplicitWeight() throws Exception {
        RuntimeSourceFixture.verify("""
                record Typeface(int weight, boolean italic, boolean bundled) {
                    static final int NORMAL=0, BOLD=1, ITALIC=2;
                    int getWeight(){return weight;} boolean isItalic(){return italic;}
                    int getStyle(){return (weight>=600?BOLD:NORMAL)|(italic?ITALIC:0);}
                    static Typeface create(Typeface face,int weight,boolean italic){return new Typeface(weight,italic,face.bundled);}
                    static Typeface create(String family,int style){throw new AssertionError("unexpected fallback");}
                }
                static class ThemeAssets {
                    static class Prepared {
                        Typeface font(int style){return new Typeface((style&1)==0?400:700,(style&2)!=0,true);}
                    }
                }
                record ShellControls(Style style) {
                    record Style(Integer textWeight,Integer textSizeSp) {}
                    Style style(int role){return style;}
                }
                record ShellAppearance(Typography typography,ShellControls controls) {
                    enum Font {SANS,SERIF,MONO}
                    record Typography(Font font,float scale) {}
                }
                static class View { boolean isAttachedToWindow(){return true;} }
                static class TextView extends View {
                    static final int AUTO_SIZE_TEXT_TYPE_NONE=0;
                    Typeface face;
                    Typeface getTypeface(){return face;} void setTypeface(Typeface value){face=value;}
                    float getTextSize(){return 12;}
                    int getAutoSizeTextType(){return 1;} void setTextSize(int unit,float value){}
                    TextView getResources(){return this;} Object getDisplayMetrics(){return this;}
                }
                static class TypedValue {
                    static final int COMPLEX_UNIT_SP=2, COMPLEX_UNIT_PX=0;
                    static float applyDimension(int unit,float val,Object metrics){return val;}
                }
                static class Binding {
                    View view; float baseSize; boolean captured; Typeface baseFace, appliedFont;
                    ShellAppearance.Typography appliedTypography; ShellControls.Style appliedControl;
                    static class Control { int role; } Control control;
                """ + RuntimeSourceFixture.methods("UiAppearance", "applyTypography") + """
                }
                public static void verify(){
                    for(boolean italic:new boolean[]{true,false}) for(int weight:new int[]{400,700}) {
                        var text=new TextView(); text.face=new Typeface(weight,italic,false);
                        var binding=new Binding(); binding.view=text;
                        var type=new ShellAppearance.Typography(ShellAppearance.Font.SANS,1);
                        var assets=new ThemeAssets.Prepared();
                        binding.applyTypography(new ShellAppearance(type,new ShellControls(null)),assets);
                        check(text.face.equals(new Typeface(weight,italic,true)),"lost host face: "+weight+", italic="+italic);
                        binding.control=new Binding.Control();
                        binding.applyTypography(new ShellAppearance(type,new ShellControls(new ShellControls.Style(500,null))),assets);
                        check(text.face.equals(new Typeface(500,italic,true)),"explicit weight changed host slant or family");
                    }
                }
                """);
    }
}

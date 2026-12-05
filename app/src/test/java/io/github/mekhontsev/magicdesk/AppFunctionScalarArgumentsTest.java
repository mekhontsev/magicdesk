package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class AppFunctionScalarArgumentsTest {
    @Test public void anInvalidSuppliedScalarNeverSelectsTheDefaultDestination() throws Exception {
        RuntimeSourceFixture.verify("""
                static class GenericDocument extends HashMap<String,Object> {
                    Object getProperty(String name){return get(name);}
                    long[] getPropertyLongArray(String name){return get(name) instanceof long[] a?a:null;}
                    String getPropertyString(String name){return get(name) instanceof String[] a && a.length>0?a[0]:null;}
                }
                static class JSONObject extends HashMap<String,Object> {}
                static void rejected(Runnable action,String key){
                    try {action.run();throw new AssertionError("accepted malformed "+key);}
                    catch(IllegalArgumentException expected){check(expected.getMessage().contains(key),"missing property name");}
                }
                public static void verify(){
                    var doc=new GenericDocument();
                    check(displayArguments(doc).isEmpty(),"absent display is not automatic");
                    for(Object value:new Object[]{new String[]{"2"},new long[]{},new long[]{2,3},new long[]{-1},
                            new long[]{(long)Integer.MAX_VALUE+1}}){
                        doc.put("displayId",value); rejected(()->displayArguments(doc),"displayId");
                    }
                    doc.put("displayId",new long[]{0});
                    check(displayArguments(doc).get("displayId").equals(0),"phone display lost");
                    check("auto".equals(optionalString(doc,"mode","auto")),"absent optional mode changed");
                    for(Object value:new Object[]{new long[]{1},new String[]{},new String[]{"a","b"}}){
                        doc.put("mode",value); rejected(()->optionalString(doc,"mode","auto"),"mode");
                        rejected(()->requiredString(doc,"mode"),"mode");
                    }
                    doc.put("mode",new String[]{" windowed "});
                    check("windowed".equals(requiredString(doc,"mode")),"valid string changed");
                }
                """ + RuntimeSourceFixture.methods("MagicDeskAppFunctionService", "displayArguments", "optionalString",
                        "requiredString").replace("throws org.json.JSONException", ""));
    }
}

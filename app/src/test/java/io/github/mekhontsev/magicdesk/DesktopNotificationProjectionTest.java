package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.*;
import java.util.Random;
import org.junit.Test;

public final class DesktopNotificationProjectionTest {
    @Test public void sharedGatewayRetainsPlacementAndUnknownCompletion() throws Exception {
        RuntimeSourceFixture.verify("""
                static class JSONException extends Exception {}
                static class ToolLaunchTarget {}
                static class AndroidDesktopAction {}
                static class DesktopAutomationResult {
                    boolean success;
                    static DesktopAutomationResult failure(String m){return new DesktopAutomationResult();}
                }
                static class DesktopNotificationListenerService {
                    static class Entry {}
                    static class Delivery {
                        int completed; AndroidDesktopAction action(){return action;}
                        void confirmed(){completed++;}
                    }
                    static Delivery active=new Delivery();
                    static Delivery prepareDelivery(Entry entry,Integer index){return entry==null?null:active;}
                }
                static final AndroidDesktopAction action=new AndroidDesktopAction();
                final ToolLaunchTarget requested=new ToolLaunchTarget();
                final DesktopAutomationResult observation=new DesktopAutomationResult();
                int calls;
                DesktopAutomationResult execute(AndroidDesktopAction a, ToolLaunchTarget t){
                    check(t==requested && a==action,"placement resolved twice");calls++;return observation;
                }
                public static void verify() throws Exception {
                    var g=new Fixture();var entry=new DesktopNotificationListenerService.Entry();
                    check(g.sendNotification(entry,null,g.requested)==g.observation,"lost unconfirmed outcome");
                    check(DesktopNotificationListenerService.active.completed==0 && g.calls==1,"replayed or consumed");
                    g.observation.success=true;check(g.sendNotification(entry,0,g.requested)==g.observation,"lost success");
                    check(DesktopNotificationListenerService.active.completed==1,"successful action not consumed");
                    check(!g.sendNotification(null,null,g.requested).success && g.calls==2,"sent obsolete action");
                }
                """ + RuntimeSourceFixture.topLevelMethods("AndroidIntegrationGateway","sendNotification"));
    }

    @Test public void boundedPreviewMatchesJoinedTrimmedLinesAtUnicodeBoundaries() {
        String[] pieces = {"", " ", "  ", "\t", "\u0000", "\ud83d\ude00", "abc", " x "};
        var random = new Random(7351);
        for (int i = 0; i < 2000; i++) {
            var lines = new String[random.nextInt(14)];
            var joined = new java.util.StringJoiner("\n");
            for (int j = 0; j < lines.length; j++) {
                if (random.nextBoolean()) {
                    lines[j] = pieces[random.nextInt(pieces.length)];
                    if (!lines[j].isEmpty()) joined.add(lines[j]);
                }
            }
            String text = joined.toString().trim();
            int limit = 1 + random.nextInt(12);
            assertEquals(text.length() > limit ? BoundedText.prefix(text, limit - 1) + "\u2026" : text,
                    DesktopNotificationMapper.preview(limit, lines));
        }
    }

    @Test public void shortPreviewDoesNotReadOrFlattenTheEntireNotification() {
        var large = new CharSequence() {
            public int length(){return 100000;}
            public char charAt(int index){assertTrue(index <= 60); return 'a';}
            public CharSequence subSequence(int start,int end){throw new AssertionError();}
            public String toString(){throw new AssertionError();}
        };
        assertEquals("a".repeat(59) + "\u2026", DesktopNotificationMapper.preview(60, large));
    }

    @Test public void onlyExposedActionSlotsCanBeExecuted() throws Exception {
        RuntimeSourceFixture.verify("""
                static class TextUtils {static boolean isEmpty(String s){return s==null||s.isEmpty();}}
                static class Notification {
                    Action[] actions;
                    static class Action {
                        Object actionIntent, inputs;String title;
                        Object getRemoteInputs(){return inputs;}
                    }
                }
                public static void verify(){
                    var n=new Notification(); var a=new Notification.Action(); n.actions=new Notification.Action[]{null,a};
                    a.title="Open";a.actionIntent=new Object();
                    check(actionAt(n,1)==a && actionAt(n,-1)==null && actionAt(n,2)==null,"index mismatch");
                    a.inputs=new Object();check(actionAt(n,1)==null,"reply-only action executed");
                    a.inputs=null;a.title="";check(actionAt(n,1)==null,"hidden action executed");
                    a.title="Open";a.actionIntent=null;check(actionAt(n,1)==null,"no intent");
                }
                """ + RuntimeSourceFixture.topLevelMethods("DesktopNotificationMapper","actionAt","canInvoke"));
    }

    @Test public void rankingUpdatesUseCallbackDataUntilAnInventoryRefillIsNeeded() throws Exception {
        RuntimeSourceFixture.verify("""
                static Object LOCK=new Object(); static Fixture owner = new Fixture();
                static java.lang.ref.WeakReference<Fixture> sInstance=new java.lang.ref.WeakReference<>(owner);
                static class Ranking {int value;}
                static class RankingMap {int reads,current=1;
                    boolean getRanking(String key,Ranking r){reads++; r.value=current;return true;}}
                record Entry(int value){Entry ranked(Ranking r){return r.value==value?this:new Entry(r.value);}}
                static Map<String,Entry> ENTRIES=new HashMap<>();
                int fetches; static int deliveries; boolean mInventoryLoaded,mInventoryTruncated;
                static int MAX_NOTIFICATIONS=2;
                void refreshActiveNotifications(RankingMap r){fetches++;mInventoryLoaded=true;}
                static void dispatchSnapshot(){deliveries++;}
                public static void verify(){
                    var r=new RankingMap();ENTRIES.put("a",new Entry(1));owner.onNotificationRankingUpdate(r);
                    check(owner.fetches==1 && r.reads==0,"missing initial inventory");
                    owner.onNotificationRankingUpdate(r);check(r.reads==1 && deliveries==0,"unchanged rank");
                    r.current=3;owner.onNotificationRankingUpdate(r);
                    check(owner.fetches==1 && deliveries==1 && ENTRIES.get("a").value()==3,"refetched active posts");
                    owner.mInventoryTruncated=true;ENTRIES.put("b",new Entry(3));owner.onNotificationRankingUpdate(r);
                    check(owner.fetches==1,"full retained inventory fetched again");
                    ENTRIES.remove("a");owner.onNotificationRankingUpdate(r);check(owner.fetches==2,"missing refill");
                    var old=owner;sInstance.clear();old.onNotificationRankingUpdate(r);
                    check(old.fetches==2,"disconnected callback fetched new notifications");
                }
                """ + RuntimeSourceFixture.topLevelMethods("DesktopNotificationListenerService","onNotificationRankingUpdate"));
    }
}

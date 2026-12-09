package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class DesktopNotificationPublicationTest {
    @Test public void queuedInvalidationSamplesLatestAndOnlyWhenObserved() throws Exception {
        RuntimeSourceFixture.verify("""
                static final Object LOCK = new Object();
                static final String TAG = "";
                record Snapshot(int version){}
                static int version, reads;
                static Snapshot createSnapshotLocked(){reads++;return new Snapshot(version);}
                interface Listener {void onNotificationsChanged(Snapshot value);}
                static final Set<Listener> LISTENERS = new LinkedHashSet<>();
                static class Log {static void w(String t,String m,Throwable e){}}
                static class DesktopNotificationListenerService {
                    static void deliverSnapshot(){Fixture.deliverSnapshot();}
                }
                static class Handler {
                    Runnable pending; boolean reject;
                    boolean post(Runnable r){if(reject)return false;
                        check(pending==null,"duplicate scheduled");pending=r;return true;}
                    void drain(){var r=pending;pending=null;r.run();}
                }
                static final Handler MAIN_HANDLER = new Handler();
                static boolean sSnapshotScheduled;
                public static void verify(){
                    dispatchSnapshot();check(MAIN_HANDLER.pending==null && reads==0,"unobserved snapshot");
                    MAIN_HANDLER.reject=true;
                    addListener(s -> {throw new IllegalStateException();});
                    check(!sSnapshotScheduled,"refusal stranded pending state");
                    MAIN_HANDLER.reject=false;
                    List<Integer> seen=new ArrayList<>();
                    Listener observer=s -> seen.add(s.version());addListener(observer);
                    version=1;dispatchSnapshot();version=2;dispatchSnapshot();
                    check(reads==0,"built outdated intermediate snapshot");
                    MAIN_HANDLER.drain();check(seen.equals(List.of(2)) && reads==1,"stale/missing delivery");
                    version=3;dispatchSnapshot();LISTENERS.clear();MAIN_HANDLER.drain();
                    check(reads==1 && !sSnapshotScheduled,"detached listener consumed a snapshot");
                }
                """ + RuntimeSourceFixture.topLevelMethods("DesktopNotificationListenerService",
                        "addListener", "deliverSnapshot", "dispatchSnapshot"));
    }

    @Test public void cancellationDoesNotRemoveReplacementOrNewNotifications() throws Exception {
        RuntimeSourceFixture.verify("""
                static final Object LOCK=new Object();
                static final String TAG="";
                static class Entry {final String key;final boolean clearable;
                    Entry(String k,boolean c){key=k;clearable=c;}}
                static final Map<String,Entry> ENTRIES=new HashMap<>();
                static final Set<String> UNREAD_KEYS=new HashSet<>();
                static class Log {static void w(String t,String m,Throwable e){}}
                static void add(String k,boolean c){ENTRIES.put(k,new Entry(k,c));UNREAD_KEYS.add(k);}
                static class AndroidDesktopAction {}
                static class DesktopNotificationListenerService {
                    int shown,cancelled;
                    void setNotificationsShown(String[] keys){shown++;}
                    void cancelNotification(String key){cancelled++;add(key,true);}
                    void cancelNotifications(String[] keys){
                        check(Set.of(keys).equals(Set.of("same","old")),"cancelled hidden/ongoing keys");
                        add("same",true);add("new",true);
                    }
                }
                static final DesktopNotificationListenerService service=new DesktopNotificationListenerService();
                static final java.lang.ref.WeakReference<DesktopNotificationListenerService> sInstance=
                        new java.lang.ref.WeakReference<>(service);
                static void dispatchSnapshot(){}
                public static void verify(){
                    add("same",true);var first=currentEntry("same");
                    check(dismissNotification("same") && UNREAD_KEYS.contains("same"),
                            "single cancellation removed replacement");
                    new Delivery(first,new AndroidDesktopAction(),true).confirmed();
                    check(service.shown==0 && service.cancelled==1 && UNREAD_KEYS.contains("same"),
                            "late open completion operated on replacement");
                    add("old",true);add("ongoing",false);check(clearAllNotifications(),"clear failed");
                    check(ENTRIES.keySet().equals(Set.of("same","new","ongoing")) &&
                            UNREAD_KEYS.equals(ENTRIES.keySet()),"cancellation removed the wrong generation");
                }
                """ + RuntimeSourceFixture.nestedClass("DesktopNotificationListenerService","Delivery")
                + RuntimeSourceFixture.topLevelMethods("DesktopNotificationListenerService",
                        "currentEntry", "markRead", "dismissNotification", "clearAllNotifications", "dismissNotifications"));
    }
}

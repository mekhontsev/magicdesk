package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class PanelSubscriptionsTest {
    @Test public void onlyTheAttachedCapturePageReceivesRecordingState() throws Exception {
        RuntimeSourceFixture.verify("""
            static class View {}
            static class DisplayRecordingController {
                interface Listener {void changed(Object value);}
                static DisplayRecordingController singleton=new DisplayRecordingController();
                static DisplayRecordingController get(){return singleton;}
                Listener listener;int adds,removes;
                void addListener(Listener l){check(listener==null,"two capture owners");listener=l;adds++;}
                void removeListener(Listener l){check(listener==l,"removed wrong owner");listener=null;removes++;}
            }
            static class UiSubscriptions {
                static class Scope {
                    boolean active=true;Runnable stop;
                    boolean isActive(){return active;}
                    void acquire(Runnable add,Runnable remove){add.run();stop=remove;}
                }
                Scope s;
                void start(java.util.function.Consumer<Scope> attach){if(s==null){s=new Scope();attach.accept(s);}}
                void stop(){if(s!=null){s.active=false;s.stop.run();s=null;}}
            }
            UiSubscriptions mObservation=new UiSubscriptions();int changes;
            void updateRecordingState(Object s){changes++;}
            """ + RuntimeSourceFixture.topLevelMethods("DisplayCapturePanelController",
                    "onViewAttachedToWindow", "onViewDetachedFromWindow") + """
            public static void verify(){
                var old=new Fixture();var current=new Fixture();var recorder=DisplayRecordingController.get();
                var v=new View();old.onViewAttachedToWindow(v);old.onViewAttachedToWindow(v);
                var retired=recorder.listener;retired.changed("recording");old.onViewDetachedFromWindow(v);
                current.onViewAttachedToWindow(v);retired.changed("stale");recorder.listener.changed("idle");
                current.onViewDetachedFromWindow(v);current.onViewDetachedFromWindow(v);
                check(old.changes==1 && current.changes==1 && recorder.adds==2 && recorder.removes==2,
                    "recording state escaped rendered page");
            }
            """);
    }

    @Test public void bypassChargingUsesDesktopBatteryEventsWithoutReReadingTheSetting() throws Exception {
        final String controller = "platform/nubia/ChargeSeparationController";
        RuntimeSourceFixture.verify("""
            static class UiSubscriptions {static class Scope {
                Runnable changed; boolean isActive(){return true;}
                void observe(Object resolver,Runnable r,Object key){changed=r;}
            }}
            static class Source {Object getContentResolver(){return this;}}
            static class Settings {static class Global {static Object getUriFor(String k){return k;}}}
            static class BatteryManager {static String EXTRA_LEVEL="level",EXTRA_SCALE="scale",EXTRA_PLUGGED="plugged";}
            record Intent(int percent,int plugged){int getIntExtra(String k,int d){
                return switch(k){case "level"->percent;case "scale"->100;case "plugged"->plugged;default->d;};
            }}
            static class ShellAccess {static boolean isReady(){return true;}}
            static final int MINIMUM_BATTERY_PERCENT=20;static final String SETTING="charge_separation_switch";
            UiSubscriptions.Scope mScope;Source mContext=new Source();boolean mSupported=true,enabled;
            State mState;int reads,reports;
            boolean readEnabled(){reads++;return enabled;}void dispatchState(){reports++;}
            """ + RuntimeSourceFixture.nestedClass(controller,"State")
                + RuntimeSourceFixture.topLevelMethods(controller,"observe","onBatteryChanged","refreshSetting","canEnable")
                + """
            public static void verify(){
                var f=new Fixture();var scope=new UiSubscriptions.Scope();f.observe(scope);
                check(f.reads==1 && !f.mState.canChange(),"unexpected initial bypass state");
                f.onBatteryChanged(new Intent(40,1));check(f.mState.canChange(),"full powered battery ignored");
                f.onBatteryChanged(new Intent(18,1));check(!f.mState.canChange(),"low battery accepted");
                f.enabled=true;scope.changed.run();f.onBatteryChanged(new Intent(17,0));
                check(f.mState.canChange() && f.mState.enabled && f.reads==2,"stale bypass mode or redundant setting lookup");
                f.mSupported=false;var other=new UiSubscriptions.Scope();f.observe(other);f.onBatteryChanged(new Intent(90,1));
                check(other.changed==null && f.reads==2 && !f.mState.canChange(),"unsupported capability acquired settings");
            }
            """);
    }

    @Test public void partialRegistrationAndLateEventsNeverOutliveTheirScope() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            interface Consumer<T> extends java.util.function.Consumer<T>{}
            static class Looper {static Looper getMainLooper(){return null;}}
            static class Handler {Handler(Looper l){}}
            record Uri(int id){}
            static abstract class ContentObserver {ContentObserver(Handler h){} abstract void onChange(boolean self);}
            static class ContentResolver {
                int registered,removed,reject; ContentObserver observer;
                void registerContentObserver(Uri uri,boolean descendants,ContentObserver o){
                    if(uri.id()==reject)throw new IllegalStateException("rejected");observer=o;registered++;
                }
                void unregisterContentObserver(ContentObserver o){check(o==observer,"wrong observer");removed++;}
            }
            static class Intent {} static class IntentFilter {IntentFilter(String s){}}
            static abstract class BroadcastReceiver {abstract void onReceive(Context c,Intent i);}
            static class Context {
                static int RECEIVER_NOT_EXPORTED=4; int adds,removes; BroadcastReceiver last; boolean refuseRemoval;
                void registerReceiver(BroadcastReceiver r,IntentFilter f,int flags){last=r;adds++;}
                void unregisterReceiver(BroadcastReceiver r){
                    check(r==last,"wrong receiver");removes++;if(refuseRemoval)throw new IllegalStateException("release");
                }
            }
            static
            """ + RuntimeSourceFixture.nestedClass("UiSubscriptions","UiSubscriptions") + """
            public static void verify(){
                var owner=new UiSubscriptions();var context=new Context();var resolver=new ContentResolver();
                int[] calls={0};Uri first=new Uri(1),second=new Uri(2);
                Consumer<UiSubscriptions.Scope> setup=scope->{
                    scope.receive(context,"battery",i->calls[0]++);
                    scope.observe(resolver,()->calls[0]++,first,second);
                };
                resolver.reject=2;context.refuseRemoval=true;
                try{owner.start(setup);throw new AssertionError("partial startup");}
                catch(IllegalStateException error){
                    check("rejected".equals(error.getMessage())&&error.getSuppressed().length==1,"lost primary failure");
                }
                check(!owner.isActive() && context.removes==1 && resolver.removed==1,"incomplete rollback");
                var retiredReceiver=context.last;var retiredObserver=resolver.observer;
                resolver.reject=0;context.refuseRemoval=false;owner.start(setup);owner.start(setup);
                retiredReceiver.onReceive(context,new Intent());retiredObserver.onChange(false);
                check(calls[0]==0,"retired callbacks reached fresh panel");
                context.last.onReceive(context,new Intent());resolver.observer.onChange(false);
                owner.stop();owner.stop();context.last.onReceive(context,new Intent());
                check(calls[0]==2 && context.adds==2 && context.removes==2 && resolver.removed==2,"unbalanced lifetimes");
                var events=new ArrayList<String>();owner.start(scope->{
                    scope.acquire(()->events.add("first"),()->events.add("release-first"));
                    scope.acquire(()->{owner.stop();owner.start(fresh->fresh.acquire(()->{},()->events.add("fresh")));},
                            ()->events.add("release-late"));
                    scope.acquire(()->events.add("invalid"),()->{});
                });
                check(owner.isActive() && events.equals(List.of("first","release-first","release-late")),"reentrant close "+events);
                owner.stop();check(events.get(3).equals("fresh"),"old owner removed fresh registration");
                var queue=new ArrayDeque<Runnable>();
                owner.start(scope->scope.observeOn(resolver,queue::add,()->calls[0]++,first,second));
                resolver.observer.onChange(false);check(queue.size()==1 && calls[0]==2,"not dispatched on owner");
                owner.stop();owner.start(scope->scope.observeOn(resolver,queue::add,()->calls[0]++,second));
                resolver.observer.onChange(false);queue.remove().run();queue.remove().run();
                check(calls[0]==3,"late change crossed registrations");owner.stop();
            }
            """, "ResourceCleanup");
    }

    @Test public void onlyAnAttachedPanelOwnsAudioPointerAndHardwareObservers() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            static class UiSubscriptions {
                Runnable stop;int starts,stops;
                static class Scope {
                    void observe(Object resolver,Runnable action,Object...keys){}
                    void receive(Activity a,String action,java.util.function.Consumer<Object> callback){}
                }
                void start(java.util.function.Consumer<Scope> attach){if(stop==null){starts++;stop=()->stops++;attach.accept(new Scope());}}
                boolean isActive(){return stop!=null;}void stop(){if(stop!=null){stop.run();stop=null;}}
            }
            static class Activity {Object getContentResolver(){return this;}Activity taskbar(){return this;}void updateBattery(Object i){}void updateKeyboardLayout(){}}
            static class Component {
                int desktop,panel,observations;void observeDesktop(UiSubscriptions.Scope s){desktop++;}
                void observePanel(UiSubscriptions.Scope s){panel++;}void observe(UiSubscriptions.Scope s){observations++;}
                void onBatteryChanged(Object intent){}
            }
            static class Intent {static String ACTION_BATTERY_CHANGED="battery";}
            static class Settings {
                static class Global {static Object getUriFor(String s){return s;}}
                static class Secure extends Global {static String DEFAULT_INPUT_METHOD;}
            }
            static class HardwareKeyboardLayoutController {static void refresh(){}static void observe(UiSubscriptions.Scope s,Runnable r){}}
            String SELECTED_INPUT_METHOD_SUBTYPE;Activity mActivity=new Activity();void update(){}
            Component mPlatformControls=new Component(),mAudio=new Component(),mPointerSpeed=new Component();
            UiSubscriptions mDesktopSubscriptions=new UiSubscriptions(),mPanelSubscriptions=new UiSubscriptions();
            """ + RuntimeSourceFixture.topLevelMethods("DesktopControlsController","start","stop","setQuickControlsVisible") + """
            public static void verify(){
                var f=new Fixture();f.setQuickControlsVisible(true);f.start();f.start();
                check(f.mPlatformControls.desktop==1 && f.mAudio.observations==0,
                        "hidden panel owns subscriptions");
                f.setQuickControlsVisible(true);f.setQuickControlsVisible(true);f.setQuickControlsVisible(false);
                f.setQuickControlsVisible(true);f.stop();f.setQuickControlsVisible(true);
                check(f.mPlatformControls.panel==2 && f.mAudio.observations==2 && f.mPointerSpeed.observations==2
                        && f.mPanelSubscriptions.stops==2 && f.mDesktopSubscriptions.stops==1,"attachment count");
            }
            """, "ResourceCleanup");
    }
}

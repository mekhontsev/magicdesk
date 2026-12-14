package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class RuntimeInputCoordinatorTest {
    @Test public void observesTheFirstInventoryAndStopsAcceptingCallbacksOnRelease() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            static final int CHANGE_DEBOUNCE_MILLIS=600;
            boolean mStarted, connected, failSnapshot; int reads, notices;
            final class Manager {
                int registered, unregistered;
                void registerInputDeviceListener(Fixture f, Handler h){registered++; connected=true;}
                void unregisterInputDeviceListener(Fixture f){unregistered++;}
            }
            static final class Handler {
                Runnable queued;
                void removeCallbacks(Runnable r){queued=null;}
                void postDelayed(Runnable r,long delay){queued=r;}
            }
            final Manager mInputManager=new Manager();
            final Handler mHandler=new Handler();
            final Runnable mRefresh=this::refresh;
            Snapshot mSnapshot=new Snapshot(false,false,false,"");
            class Listener { void onInputStateChanged(Snapshot s,boolean k,boolean m,boolean i){notices++;} }
            final Set<Listener> mListeners=new LinkedHashSet<>();
            Snapshot inspect(){reads++; if(failSnapshot) throw new IllegalStateException("enumeration");
                return new Snapshot(connected,false,false,"");}
            public static void verify(){
                var f=new Fixture();
                var viewer=f.new Listener(); var route=f.new Listener();
                check(f.subscribe(viewer).hardwareKeyboard,"device attached at registration missed in initial state");
                check(f.subscribe(route).hardwareKeyboard && f.mInputManager.registered==1,"registered twice");
                f.unsubscribe(viewer); f.unsubscribe(viewer);
                check(f.mStarted && f.mInputManager.unregistered==0,"viewer stopped live routing inventory");
                f.connected=false; f.refresh();
                check(f.notices==1,"detached viewer got hotplug or route missed it");
                f.scheduleRefresh(); Runnable late=f.mHandler.queued;
                f.unsubscribe(route); f.unsubscribe(route);
                int reads=f.reads; late.run(); f.scheduleRefresh();
                check(f.reads==reads && f.notices==1 && f.mHandler.queued==null,"stopped owner processed callback");
                check(f.mInputManager.unregistered==1,"unregistered twice");
                f.failSnapshot=true;
                try{f.start(); throw new AssertionError("ignored enumeration failure");}
                catch(IllegalStateException expected){check("enumeration".equals(expected.getMessage()),"lost cause");}
                check(f.mInputManager.unregistered==2 && !f.mStarted,"failed start leaked subscription");
                f.failSnapshot=false; check(f.start().hardwareKeyboard,"retry did not register");
                f.stop();
            }
            """ + RuntimeSourceFixture.methods("RuntimeInputCoordinator", "subscribe", "unsubscribe", "start", "stop", "scheduleRefresh", "refresh")
                + RuntimeSourceFixture.nestedClass("RuntimeInputCoordinator","Snapshot"), "ResourceCleanup");
    }

    @Test public void deviceLabelCannotClaimOrLoseTheVirtualMouseIdentity() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            record InputDevice(String name, int vendor, int product) {
                static final int SOURCE_MOUSE=0x2002, SOURCE_KEYBOARD=0x101, KEYBOARD_TYPE_ALPHABETIC=2;
                static InputDevice mouse;
                static int[] getDeviceIds(){return new int[]{7};}
                static InputDevice getDevice(int id){return mouse;}
                String getName(){return name;} String getDescriptor(){return "descriptor";}
                int getSources(){return SOURCE_MOUSE;} int getKeyboardType(){return 0;}
                boolean isVirtual(){return false;} boolean isExternal(){return true;}
                int getVendorId(){return vendor;} int getProductId(){return product;}
            }
            static final String MOUSE_NAME = "MagicDesk Mouse";
            boolean hasConfiguredHardKeyboard(){return false;}
            public static void verify(){
                var f=new Fixture();
                InputDevice.mouse=new InputDevice(MOUSE_NAME,0x1234,1);
                var physical=f.inspect();
                check(physical.externalMouse && !physical.magicDeskMouse, "physical mouse lost to a label");
                InputDevice.mouse=new InputDevice("localized pointer",0x4d44,1);
                var own=f.inspect();
                check(own.magicDeskMouse && !own.externalMouse, "uinput identity lost to a label");
            }
            """ + RuntimeSourceFixture.methods("RuntimeInputCoordinator", "inspect", "isExternalAlphabeticKeyboard")
                + RuntimeSourceFixture.nestedClass("RuntimeInputCoordinator", "Snapshot"), "DesktopInputDevice");
    }
}

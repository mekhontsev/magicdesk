package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class LinuxGamepadObservationTest {
    @Test public void rejectedClientRollsBackOnlyItsOwnResources() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class Log { static void w(String a,String b,Throwable failure){} }
                static final Object MAIN=new Object();
                final java.util.concurrent.atomic.AtomicBoolean closed=new java.util.concurrent.atomic.AtomicBoolean();
                final Map<Integer,AndroidGamepad> devices=new HashMap<>();
                final List<Connection> connections=new ArrayList<>();
                boolean observing;
                static class Manager {
                    int registrations, removals; boolean fail;
                    void registerInputDeviceListener(Fixture f,Object h){registrations++;}
                    void unregisterInputDeviceListener(Fixture f){removals++;}
                    int[] getInputDeviceIds(){if(fail)throw new IllegalStateException("unplugged");return new int[]{9};}
                }
                final Manager inputs=new Manager();
                static class AndroidGamepad { byte[] description(){return new byte[0];} }
                static class GamepadWire {
                    static final int READY=1;
                    static java.nio.ByteBuffer packet(int type,int slot,int len){return java.nio.ByteBuffer.allocate(0);}
                }
                void updateDevice(int id){devices.put(id,new AndroidGamepad());}
                void removeDevice(int id){devices.remove(id);}
                void renderRumble(){}
                void neutralize(){}
                static class Connection {
                    boolean fail,closed,started;
                    void send(byte[] packet){}
                    void start(){if(fail)throw new IllegalStateException("reader");started=true;}
                    void close(){closed=true;}
                }
                public static void verify(){
                    var f=new Fixture();
                    f.inputs.fail=true;
                    var rejected=new Connection();
                    f.attach(rejected);
                    check(rejected.closed && !f.observing && f.inputs.removals==1,"failed enumeration leaked client or listener");
                    f.inputs.fail=false;
                    var retained=new Connection();
                    f.attach(retained);
                    check(retained.started && f.devices.containsKey(9),"new client did not recover");
                    var broken=new Connection(); broken.fail=true;
                    f.attach(broken); f.detach(broken);
                    check(broken.closed && f.connections.equals(List.of(retained)) && f.observing,"failed sibling revoked healthy client");
                    f.detach(retained);f.detach(retained);
                    f.onInputDeviceAdded(10);f.onInputDeviceChanged(11);
                    check(f.inputs.removals==2 && f.devices.isEmpty(),"late event rebuilt inactive inventory");
                }
                """ + RuntimeSourceFixture.methods("LinuxGamepads","attach","detach","stopObserving",
                        "onInputDeviceAdded","onInputDeviceChanged","onInputDeviceRemoved")
                        .replace("android.util.Log.", "Log."), "ResourceCleanup");
    }
}

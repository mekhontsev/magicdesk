package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class PhoneOrientationLeaseTest {
    @Test public void everyRestoreIsAttemptedWithoutReplacingTheAcquisitionFailure() throws Exception {
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
            static class Display {static int DEFAULT_DISPLAY=0;int getRotation(){return 2;}}
            static class DisplayManager {Display getDisplay(int id){return new Display();}}
            static class Context {
                DisplayManager getSystemService(Class<?> type){return new DisplayManager();}
                Object getContentResolver(){return this;}
            }
            static class Settings {static class System {
                static String ACCELEROMETER_ROTATION="auto", USER_ROTATION="user";
                static int auto=1,angle=3;
                static int getInt(Object resolver,String key,int fallback){return key.equals("auto")?auto:angle;}
            }}
            static class ShellAccess {
                static List<String> calls=new ArrayList<>();static Map<String,Exception> failures=new HashMap<>();
                static void run(String command)throws IOException {
                    if(command.endsWith("lock 2")) {Settings.System.auto=0;Settings.System.angle=2;}
                    if(command.endsWith("free")) Settings.System.auto=1;
                    if(command.endsWith("user_rotation 3")) Settings.System.angle=3;
                    calls.add(command);var e=failures.get(command);
                    if(e instanceof IOException checked)throw checked;
                    if(e instanceof RuntimeException unchecked)throw unchecked;
                }
            }
            static
            """ + RuntimeSourceFixture.nestedClass("PhoneOrientationLease","PhoneOrientationLease") + """
            public static void verify() throws Exception {
                String lock="/system/bin/wm user-rotation -d 0 lock 2",free="/system/bin/wm user-rotation -d 0 free";
                String angle="/system/bin/settings put system user_rotation 3",auto="/system/bin/settings put system accelerometer_rotation 1";
                var denied=new SecurityException("denied");var angleError=new IOException("angle");
                var initial=new IOException("lock");
                ShellAccess.failures.put(lock,initial);ShellAccess.failures.put(free,denied);ShellAccess.failures.put(angle,angleError);
                try{PhoneOrientationLease.open(new Context());throw new AssertionError("acquired");}
                catch(IOException expected){check(expected==initial,"lost initial error");}
                check(ShellAccess.calls.equals(List.of(lock,free,angle,auto)),"missed restore: "+ShellAccess.calls);
                check(Arrays.equals(initial.getSuppressed(),new Throwable[]{denied})
                        && Arrays.equals(denied.getSuppressed(),new Throwable[]{angleError}),"lost cleanup evidence");
                ShellAccess.calls.clear();ShellAccess.failures.clear();var lease=PhoneOrientationLease.open(new Context());
                lease.close();lease.close();
                check(ShellAccess.calls.equals(List.of(lock,free,angle,auto)),"normal close repeated or skipped restore");
                ShellAccess.calls.clear();
                lease=PhoneOrientationLease.open(new Context());
                Settings.System.angle=1;
                lease.close();
                check(ShellAccess.calls.equals(List.of(lock)),"user changed rotation was overwritten");
                ShellAccess.calls.clear();
                Settings.System.angle=2;
                lease=PhoneOrientationLease.open(new Context());
                lease.close();
                check(ShellAccess.calls.isEmpty(),"claimed an existing rotation lock");
            }
            """, "ResourceCleanup", "SettingChange");
    }
}

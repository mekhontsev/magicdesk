package io.github.mekhontsev.magicdesk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.File;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class DesktopCaptureFileTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void bothFormatsFollowClientProfile() {
        for (int id : new int[]{0, 10}) {
            var storage = ProfileSharedStorage.forProfile(id);
            File root = storage.root;
            assertEquals("/storage/emulated/" + id + "/Desktop", storage.desktop);
            assertEquals("/storage/emulated/" + id + "/Download", storage.downloads);
            assertEquals(new File("/storage/emulated/" + id + "/Movies/MagicDesk"),
                    DesktopCaptureFile.RECORDING.createPath(root).getParentFile());
            assertEquals(new File("/storage/emulated/" + id + "/Pictures/Screenshots"),
                    DesktopCaptureFile.SCREENSHOT.createPath(root).getParentFile());
        }
        assertThrows(IllegalArgumentException.class, () -> ProfileSharedStorage.forProfile(-1));
    }

    @Test public void serviceAdmitsOnlyDirectOutputsForItsProfile() throws Exception {
        File root = temporary.newFolder("10").getCanonicalFile();
        var kind = DesktopCaptureFile.RECORDING;
        File output = kind.createPath(root);
        Files.createDirectories(output.getParentFile().toPath());
        assertEquals(output.getPath(), kind.requirePath(root, output.getPath()));
        File other = kind.createPath(temporary.newFolder("0"));
        assertThrows(IllegalArgumentException.class, () -> kind.requirePath(root, other.getPath()));
        assertThrows(IllegalArgumentException.class, () -> kind.requirePath(root,
                new File(output.getParentFile(), ".recording/test.mp4").getPath()));
        assertThrows(IllegalArgumentException.class, () -> kind.requirePath(root,
                DesktopCaptureFile.SCREENSHOT.createPath(root).getPath()));
        Files.createDirectories(other.getParentFile().toPath());
        Files.createFile(other.toPath());
        Files.createSymbolicLink(output.toPath(), other.toPath());
        assertThrows(IllegalArgumentException.class, () -> kind.requirePath(root, output.getPath()));
    }

    @Test public void screenshotPublicationCommitsOnlyCompleteClosedImages() throws Exception {
        RuntimeSourceFixture.verify("""
            static record Uri(int id) {}
            static class MediaStore {
                static String VOLUME_EXTERNAL_PRIMARY="primary";
                static class MediaColumns {
                    static String DISPLAY_NAME="name",RELATIVE_PATH="path",MIME_TYPE="type",IS_PENDING="pending";
                }
                static class Images {static class Media {static Uri getContentUri(String v) {
                    check(v.equals("primary"),"volume"); return new Uri(0);}}}
            }
            static class ContentValues extends HashMap<String,Object> {}
            interface PngWriter {void write(OutputStream out) throws IOException;}
            static Fixture SCREENSHOT=new Fixture();
            String directory="Pictures/Screenshots",mimeType="image/png";
            String displayName(){return "test.png";}
            static class ContentResolver {
                final Uri owned=new Uri(7);
                int fail, deletes, updates; boolean closed;
                Uri insert(Uri collection,ContentValues v){
                    check(collection.id()==0 && v.get("pending").equals(1) &&
                        v.get("path").equals("Pictures/Screenshots") && v.get("type").equals("image/png"),"insert");
                    return fail==1?null:owned;}
                OutputStream openOutputStream(Uri row){check(row==owned,"open");return fail==2?null:
                    new ByteArrayOutputStream(){public void close() throws IOException {
                        closed=true; if(fail==4)throw new IOException("close");}};}
                int update(Uri row,ContentValues v,Object a,Object b){
                    check(row==owned && closed && v.size()==1 && v.get("pending").equals(0),"early publish");
                    updates++;return fail==5?0:1;}
                int delete(Uri row,Object a,Object b){check(row==owned,"delete");deletes++;
                    if(fail==6)throw new SecurityException("delete");return 1;}
            }
            """ + RuntimeSourceFixture.topLevelMethods("DesktopCaptureFile","saveScreenshot") + """
            public static void verify() throws Exception {
                for(int i=0;i<=6;i++){
                    ContentResolver r=new ContentResolver(); r.fail=i;
                    try{saveScreenshot(r,out->{out.write(1);
                            if(r.fail==3||r.fail==6)throw new IOException("write");});
                        check(i==0,"unexpected success");}
                    catch(IOException error){check(i!=0,"unexpected failure");
                        if(i==6)check(error.getMessage().equals("write") && error.getSuppressed().length==1,"lost cause");}
                    check(r.deletes==(i<2?0:1) && r.updates==(i==0||i==5?1:0),"cleanup or commit");
                    check(r.closed==(i==0||i>=3),"leaked stream");
                }
            }
            """);
    }

    @Test public void scanRefusalDoesNotTurnASavedCaptureIntoAFailure() throws Exception {
        RuntimeSourceFixture.verify("""
            static class Context {}
            static class MediaScannerConnection {
                static int attempts;
                static void scanFile(Context c,String[] paths,String[] types,Object listener) {
                    attempts++; throw new SecurityException();
                }
            }
            static class Log {static void w(String tag,String msg,Throwable e){}}
            String mimeType="video/mp4";
            """ + RuntimeSourceFixture.topLevelMethods("DesktopCaptureFile","notifyGallery") + """
            public static void verify(){new Fixture().notifyGallery(new Context(),"saved.mp4");
                check(MediaScannerConnection.attempts==1,"scan not requested");}
            """);
    }
}

package io.github.mekhontsev.magicdesk.documents;

import io.github.mekhontsev.magicdesk.ByteStreams;

import android.app.Activity;
import android.app.Instrumentation;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Bundle;
import android.provider.DocumentsContract;
import io.github.mekhontsev.magicdesk.UnixSocketEndpoint;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Real Android persisted permissions, cross-UID provider, admission and FUSE wire IO. */
public final class FolderInstrumentation extends Instrumentation {
    private Bundle options;
    @Override public void onCreate(Bundle args) { super.onCreate(args); options=args; start(); }
    @Override public void onStart() {
        var report=new Bundle();
        try {
            String outcome=options.containsKey("devices") ? io.github.mekhontsev.magicdesk.DeviceProviderQualification.verify(
                    getTargetContext().getCacheDir().toPath())
                    : options.containsKey("video") ? video(options.getString("video"))
                    : options.containsKey("storage") ? storage(options.getString("storage"))
                    : options.containsKey("publication") ? publication(options.getString("publication"))
                    : options.containsKey("online") ? io.github.mekhontsev.magicdesk.guestapp.NetworkQualification.verify(
                    getTargetContext(),Boolean.parseBoolean(options.getString("online")),options.getString("rootfs")) : test();
            report.putString("stream","PASS "+outcome+"\n"); finish(Activity.RESULT_OK,report);
        }
        catch (Throwable e) { report.putString("stream",android.util.Log.getStackTraceString(e)); finish(Activity.RESULT_CANCELED,report); }
    }
    private static void check(boolean ok,String message) { if (!ok) throw new AssertionError(message); }

    private String video(String node) throws Exception {
        var app = getTargetContext();
        var home = app.getDataDir().toPath();
        provision(app);
        try (var provider = io.github.mekhontsev.magicdesk.VideoProvider.local();
             var idle = new LocalSocket(LocalSocket.SOCKET_SEQPACKET)) {
            check(provider != null, "local admission");
            idle.connect(new LocalSocketAddress(provider.name()));
            idle.setSoTimeout(5000);
            String cli = app.getApplicationInfo().nativeLibraryDir + "/libshroot_cli.so";
            run(app, home, java.util.List.of(cli, "exec", home.resolve("linux").toString(),
                    "--render-provider", provider.name(), "--", "/md-ivf-test", node, "/md-video-1080.ivf"));
            String output = java.nio.file.Files.readString(home.resolve("output"));
            check(output.contains("frames=240 changes=239"), output);
            provider.close();
            // EVENT_WAIT: closing the owner must wake the idle queue without another request.
            check(idle.getInputStream().read() == -1, "retained packet connection");
            return "video uid=" + android.os.Process.myUid() + " " + output;
        }
    }

    private String storage(String expected) throws Exception {
        var app=getTargetContext();
        check(expected.equals("granted") || expected.equals("denied"),"unknown storage phase");
        boolean granted=expected.equals("granted");
        check(PhoneStorage.granted()==granted,"unexpected Android permission");
        check(PhoneStorage.primary(app,false).getCanonicalFile().equals(
                new java.io.File("/sdcard").getCanonicalFile()),"Shell source must use the client profile");
        var settings=PhoneStorage.capsule(app);
        check(settings.needsAppGrant(),"capsule requires its own permission");
        check(settings.phoneStorage()==PhoneStorage.OFF,"requires default storage settings");
        check(settings.phoneStorage().arguments(app).isEmpty(),"default mount");
        try {
            for (var mode:java.util.List.of(PhoneStorage.READ_ONLY,PhoneStorage.READ_WRITE)) {
                settings.phoneStorage(mode);
                var saved=PhoneStorage.capsule(app).phoneStorage();
                check(saved==mode,"mode round trip");
                if (granted) {
                    var args=saved.arguments(app);
                    check(args.size()==3 && args.get(0).equals(mode==PhoneStorage.READ_ONLY ?
                            "--bind-ro-create" : "--bind-create") && args.get(2).equals("/sdcard"),"bind arguments");
                    check(new java.io.File(args.get(1)).getCanonicalFile().equals(
                            new java.io.File("/sdcard").getCanonicalFile()),"wrong profile");
                } else {
                    try {
                        saved.arguments(app);
                        throw new AssertionError("configured mount ignored without grant");
                    } catch (IOException denied) {
                        check(denied.getMessage().contains("/sdcard"),"actionable denial");
                    }
                }
            }
        } finally { settings.phoneStorage(PhoneStorage.OFF); }
        check(PhoneStorage.capsule(app).phoneStorage().arguments(app).isEmpty(),"cannot disable mount");
        return "phone storage "+expected+", both modes and disconnect";
    }
    private static ByteBuffer bytes(int size) { return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN); }
    private static ByteBuffer call(LocalSocket socket,int op,long ino,byte[] body,int expected) throws Exception {
        var req=bytes(40+body.length); req.putInt(req.capacity()).putInt(op).putLong(71).putLong(ino);
        req.position(40); req.put(body);
        socket.getOutputStream().write(req.array());
        var in=new DataInputStream(socket.getInputStream()); var header=bytes(16); in.readFully(header.array());
        int size=header.getInt(),error=header.getInt();
        check(error==expected && header.getLong()==71 && size>=16 && size<=16400,"op="+op+" errno="+error);
        var reply=bytes(size-16); in.readFully(reply.array()); return reply;
    }
    private static void checkMount(String endpoint,boolean rw) throws Exception {
        checkMount(endpoint,rw,"read-only");
    }
    private static void checkMount(String endpoint,boolean rw,String expected) throws Exception {
        try (var s=new LocalSocket()) {
            s.connect(new LocalSocketAddress(endpoint.substring(1))); s.setSoTimeout(5000);
            call(s,26,0,bytes(16).putInt(7).putInt(31).array(),0);
            long node=call(s,1,1,"token\0".getBytes(StandardCharsets.UTF_8),0).getLong();
            if (rw) call(s,14,node,bytes(8).putInt(3).array(),-android.system.OsConstants.EINVAL);
            call(s,14,node,bytes(8).putInt(2).array(),rw ? 0 : -android.system.OsConstants.EROFS);
            long handle=call(s,14,node,bytes(8).putInt(rw ? 2 : 0).array(),0).getLong();
            byte[] body=bytes(40).putLong(handle).putLong(0).putInt(9).array();
            check(new String(call(s,15,node,body,0).array(),StandardCharsets.UTF_8).equals(expected),"read token");
            if (rw) {
                byte[] same="token\0token\0".getBytes(StandardCharsets.UTF_8);
                call(s,12,1,bytes(8+same.length).putLong(1).put(same).array(),0);
                call(s,45,1,bytes(16+same.length).putLong(1).putInt(1).putInt(0).put(same).array(),
                        -android.system.OsConstants.EEXIST);
                var write=bytes(49); write.put(body).put("rewritten".getBytes(StandardCharsets.UTF_8));
                check(call(s,16,node,write.array(),0).getInt()==9,"write count");
                check(new String(call(s,15,node,body,0).array(),StandardCharsets.UTF_8).equals("rewritten"),"read after write");
            }
            call(s,18,node,bytes(24).putLong(handle).array(),0);
            byte[] create=bytes(20).putInt(2).putInt(0644).putInt(0).putInt(0).put(new byte[]{'n','e','w',0}).array();
            var created=call(s,35,1,create,rw ? 0 : -android.system.OsConstants.EROFS);
            if (rw) {
                long ino=created.getLong(),fh=created.getLong(128);
                call(s,18,ino,bytes(24).putLong(fh).array(),0);
                var rename=bytes(18).putLong(1).put("new\0moved\0".getBytes(StandardCharsets.UTF_8));
                call(s,12,1,rename.array(),0);
                check(call(s,1,1,"moved\0".getBytes(StandardCharsets.UTF_8),0).getLong()==ino,"rename retained open node");
                call(s,10,1,"moved\0".getBytes(StandardCharsets.UTF_8),0);
                call(s,1,1,"moved\0".getBytes(StandardCharsets.UTF_8),-android.system.OsConstants.ENOENT);
                long dir=call(s,27,1,bytes(8).array(),0).getLong();
                var entries=call(s,28,1,bytes(40).putLong(dir).putLong(0).putInt(4096).array(),0);
                check(new String(entries.array(),StandardCharsets.ISO_8859_1).contains("token"),"directory entries");
                call(s,29,1,bytes(24).putLong(dir).array(),0);
            }
        }
    }
    private static void provision(android.content.Context app) throws Exception {
        var home=app.getDataDir().toPath();
        var store=home.resolve("linux");
        check(!java.nio.file.Files.exists(store),"requires a fresh test APK");
        var tar=home.resolve("files-fixture.tar");
        try (var input=app.getAssets().open("files-fixture.tar")) {
            java.nio.file.Files.copy(input,tar);
        }
        String cli=app.getApplicationInfo().nativeLibraryDir+"/libshroot_cli.so";
        String image=home.resolve("fixture").toString();
        run(app,home,java.util.List.of(cli,"rootfs",tar.toString(),image));
        run(app,home,java.util.List.of(cli,"create",image,store.toString()));
    }

    private static final String OFFER=FixtureDocuments.TARGET+".OFFER";
    private static void cancellation(android.content.Context app,LinuxShare share) throws Exception {
        var local=LocalLinuxCommand.capsule(app).files(app.getDataDir().toPath().resolve("linux"));
        var cancelled=new android.os.CancellationSignal();
        var released=new java.util.concurrent.atomic.AtomicBoolean();
        var pending=new LinuxFileExecutor(local.uid(),local.store(),local.libraries(),local.endpoints(),
                (args,exited) -> {
                    cancelled.cancel();
                    return () -> released.set(true);
                });
        try (var session=new LinuxShareSession(share)) {
            try {
                session.use(k->pending,cancelled,t->{throw new AssertionError("cancelled request executed");});
                throw new AssertionError("cancelled request returned");
            } catch (android.os.OperationCanceledException expected) { }
            check(released.get(),"cancelled helper retained");
            check(session.use(k->local,null,t->t.root.inode())==share.inode(),"fresh connection after cancel");
        }
    }

    private String publication(String phase) throws Exception {
        var app=getTargetContext();
        var provider=LinuxDocumentsProvider.local(app);
        var scope=FolderMounts.INDEPENDENT;
        var catalog=new FolderMounts(app);
        if ("publish".equals(phase)) {
            provision(app);
            var root=provider.publish(scope,"Documents","~/Projects","",true,null);
            cancellation(app,root);
            String file=provider.createDocument(root.id(),"text/plain","token");
            try (var output=new android.os.ParcelFileDescriptor.AutoCloseOutputStream(provider.openDocument(file,"wt",null))) {
                output.write("read-only".getBytes(StandardCharsets.UTF_8));
            }
            var uri=DocumentsContract.buildTreeDocumentUri(app.getPackageName()+LinuxDocumentsProvider.SUFFIX,root.id());
            try {
                catalog.remember(scope,uri,"Work",3,true);
                throw new AssertionError("self mount accepted");
            } catch (IOException expected) { check(expected.getMessage().contains("own Linux"),"self mount policy"); }
            String recipient=FixtureDocuments.TARGET+".peer";
            check(app.getPackageManager().checkSignatures(app.getPackageName(),recipient)==0,"test APK signatures");
            app.grantUriPermission(recipient,uri,3
                    |android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    |android.content.Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            var done=new java.util.concurrent.CountDownLatch(1);
            app.sendOrderedBroadcast(new android.content.Intent(OFFER).setPackage(recipient).putExtra("tree",uri),
                    null,new android.content.BroadcastReceiver() {
                        @Override public void onReceive(android.content.Context c,android.content.Intent i) { done.countDown(); }
                    },null,0,null,null);
            // EVENT_WAIT: let the recipient persist its grant before instrumentation stops the owner.
            check(done.await(10,java.util.concurrent.TimeUnit.SECONDS),"grant handoff timed out");
            return uri.toString();
        }
        if ("receive".equals(phase)) {
            // am instrument force-stops its target and drops transient grants.
            // Request the offer only once this recipient is running, as DocumentsUI does.
            String publisher=FixtureDocuments.TARGET;
            check(app.getPackageName().equals(publisher+".peer"),"separate recipient APK required");
            String grant="am instrument -w -e publication publish"
                    +" "+publisher+".test/"+getClass().getName();
            var receipt=new java.util.concurrent.CompletableFuture<android.net.Uri>();
            var offer=new android.content.BroadcastReceiver() {
                @Override public void onReceive(android.content.Context c,android.content.Intent intent) {
                    try {
                        var uri=intent.getParcelableExtra("tree",android.net.Uri.class);
                        check((publisher+LinuxDocumentsProvider.SUFFIX).equals(uri.getAuthority()),"test grant authority");
                        app.getContentResolver().takePersistableUriPermission(uri,3);
                        receipt.complete(uri);
                    } catch (Throwable error) { receipt.completeExceptionally(error); }
                }
            };
            app.registerReceiver(offer,new android.content.IntentFilter(OFFER),android.content.Context.RECEIVER_EXPORTED);
            String result;
            try (var reply=new android.os.ParcelFileDescriptor.AutoCloseInputStream(getUiAutomation()
                    .executeShellCommand(grant))) {
                result=new String(ByteStreams.readAll(reply),StandardCharsets.UTF_8).trim();
            } finally { app.unregisterReceiver(offer); }
            check(result.startsWith("PASS content://"+publisher+LinuxDocumentsProvider.SUFFIX+"/tree/"),result);
            check(receipt.isDone(),"missing tree grant");
            var uri=receipt.get();
            var mount=catalog.remember(scope,uri,"Work",3,true);
            check(catalog.available(mount),"tree grant");
            return "persisted cross-UID grant";
        }
        if ("mount".equals(phase)) {
            var mounted=catalog.list(scope).get(0);
            check(catalog.available(mounted),"tree grant after restart");
            var tree=new DocumentTree(app.getContentResolver(),mounted);
            check(tree.stat(tree.root()).directory(),"published folder not available");
            if (!java.nio.file.Files.exists(app.getDataDir().toPath().resolve("linux"))) provision(app);
            try (var lease=FolderMountLease.open(app,scope,android.os.Process.myUid(),(name,uid,timeout,receiver) ->
                    new UnixSocketEndpoint(name,uid,timeout,receiver,app.getCacheDir().toPath()))) {
                var args=lease.arguments();
                check(args.size()==3 && "/mnt/android/Work".equals(args.get(2)),"guest mount target");
                var command=new java.util.ArrayList<>(java.util.List.of(
                        app.getApplicationInfo().nativeLibraryDir+"/libshroot_cli.so","exec",
                        app.getDataDir().toPath().resolve("linux").toString()));
                command.addAll(args);
                // The same published tree is reachable by two independent Linux mounts.
                command.addAll(java.util.List.of("--bind-fuse-ro",args.get(1),"/mnt/android/Read only",
                        "--","/bin/client-guest","external-folders"));
                run(app,app.getDataDir().toPath(),command);
                checkMount(args.get(1),true,"updatedly");
            }
            return "cross-UID Linux tree via Android folders";
        }
        if ("revoke".equals(phase)) {
            var original=provider.shares(scope).get(0);
            var tree=provider.queryChildDocuments(original.id(),new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME},"");
            String file=null;
            try (tree) { while (tree.moveToNext()) if ("token".equals(tree.getString(1))) file=tree.getString(0); }
            check(file!=null,"missing token");
            try (var input=new android.os.ParcelFileDescriptor.AutoCloseInputStream(provider.openDocument(file,"r",null))) {
                check("rewritten".equals(new String(ByteStreams.readAll(input),StandardCharsets.UTF_8)),"write not persisted");
            }
            provider.unpublish(original);
            var replacement=provider.publish(scope,"Documents",original.directory(),"",false,null);
            check(!original.id().equals(replacement.id()),"publication identity reused");
            try {
                provider.openDocument(file,"r",null).close();
                throw new AssertionError("stale grant reopened");
            } catch (java.io.FileNotFoundException expected) { }
            try {
                provider.createDocument(replacement.id(),"text/plain","forbidden");
                throw new AssertionError("read-only write");
            } catch (java.io.FileNotFoundException expected) { }
            return "revoke, republish and read-only";
        }
        if ("revoked".equals(phase)) {
            var mount=catalog.list(scope).get(0);
            check(!catalog.available(mount),"persisted grant retained");
            catalog.forget(mount);
            return "recipient grant revoked";
        }
        throw new IllegalArgumentException(phase);
    }

    private String test() throws Exception {
        var app=getTargetContext();
        var catalog=new FolderMounts(app);
        var read=DocumentsContract.buildTreeDocumentUri(FixtureDocuments.AUTH,"read");
        var write=DocumentsContract.buildTreeDocumentUri(FixtureDocuments.AUTH,"write");
        String mode=options.getString("phase","");
        String glyph=new String(Character.toChars(0x1D11E));
        check(FolderMounts.alias(glyph.repeat(10000)).equals(glyph.repeat(45)),"bounded UTF-8 mount name");
        if (mode.equals("restore")) {
            catalog.releaseOrphans();
            var rows=catalog.list("restart");
            check(rows.size()==1 && catalog.available(rows.get(0)),"durable grant after process restart");
            catalog.forget(rows.get(0));
            return "grant and folder setting survived process restart";
        }
        // Like launching DocumentsUI, wake the freshly installed fixture provider
        // before requesting consent. This call grants no URI or shell authority.
        try (var reply=new android.os.ParcelFileDescriptor.AutoCloseInputStream(getUiAutomation()
                .executeShellCommand("content call --uri content://"+FixtureDocuments.TARGET+".test.grants --method ready"))) {
            check(new String(ByteStreams.readAll(reply),StandardCharsets.UTF_8).contains("Bundle"),"fixture provider not ready");
        }
        app.getContentResolver().call(FixtureDocuments.TARGET+".test.grants","offerTestTrees",null,null);
        if (mode.equals("save")) {
            catalog.remember("restart",read,"Restart",3,false);
            return "saved read-only grant before process exit";
        }
        String rootfs=options.getString("rootfs");
        try {
            var a=catalog.remember("test",read,"Same",3,false);
            var b=catalog.remember("test",write,"Same",3,true);
            check(a.target().equals("/mnt/android/Same") && b.target().equals("/mnt/android/Same (2)"),"unique paths");
            check(catalog.status("test").equals(java.util.List.of(
                    new FolderMounts.Status(a,true),new FolderMounts.Status(b,true))),"folder list scopes and permissions");
            try (var mounted=FolderMountLease.open(app,"test",android.os.Process.myUid(),(name,uid,timeout,receiver) ->
                    new UnixSocketEndpoint(name,uid,timeout,receiver,app.getCacheDir().toPath()))) {
                var args=mounted.arguments(); check(args.size()==6,"two trees");
                checkMount(args.get(1),false); checkMount(args.get(4),true);
            }
            var sibling=catalog.remember("other",write,"Same",3,false);
            catalog.forget(b);
            check(catalog.held(write)==FolderMounts.READ && catalog.available(sibling),"other scope read retained");
            catalog.takeTemporary(read,3); catalog.releaseTemporary(read,3);
            check(catalog.available(a) && catalog.held(read)==FolderMounts.READ,"temporary grant did not revoke folder");
            if (rootfs!=null) {
                catalog.remember("native",read,"Read only",3,false);
                catalog.remember("native",write,"Work",3,true);
                nativeGuest(app,rootfs);
            }
            app.getContentResolver().call(FixtureDocuments.TARGET+".test.grants","revokeReadTree",null,null);
            check(!catalog.available(a),"revoked grant detected");
            check(catalog.status("test").equals(java.util.List.of(new FolderMounts.Status(a,false))),
                    "folder list sees revocation and forget");
            try (var mounts=FolderMountLease.open(app,"test",android.os.Process.myUid(),(name,uid,timeout,r) ->
                    new UnixSocketEndpoint(name,uid,timeout,r,app.getCacheDir().toPath())); var s=new LocalSocket()) {
                s.connect(new LocalSocketAddress(mounts.arguments().get(1).substring(1)));
                s.setSoTimeout(5000);
                call(s,26,0,bytes(16).putInt(7).putInt(31).array(),0);
                call(s,1,1,"token\0".getBytes(StandardCharsets.UTF_8),-android.system.OsConstants.EACCES);
            }
        } finally {
            for (String scope : new String[]{"test","other","native"})
                for (var row:catalog.list(scope)) catalog.forget(row);
        }
        check(catalog.held(read)==0 && catalog.held(write)==0,"released last connections");
        return "persisted grants, two mounts, read/write, read-only and forget"+(rootfs==null ? "" : "; native guest IO and umount twice");
    }
    private static void nativeGuest(android.content.Context app,String archive) throws Exception {
        var dir=java.nio.file.Files.createTempDirectory(app.getCacheDir().toPath(),"folder-guest-");
        var command=java.util.List.of(app.getApplicationInfo().nativeLibraryDir+"/libshroot_cli.so","--library",dir.resolve("library").toString());
        try (var mount=FolderMountLease.open(app,"native",android.os.Process.myUid(),(name,uid,timeout,recv) ->
                new UnixSocketEndpoint(name,uid,timeout,recv,app.getCacheDir().toPath()))) {
            var install=new java.util.ArrayList<>(command);
            install.addAll(java.util.List.of("install",archive,"--rootfs","--name","test"));
            run(app,dir,install);
            var guest=new java.util.ArrayList<>(command); guest.addAll(java.util.List.of("exec","test"));
            guest.addAll(mount.arguments()); guest.addAll(java.util.List.of("--","/bin/client-guest","external-folders"));
            run(app,dir,guest); run(app,dir,guest);
        } finally {
            try (var files=java.nio.file.Files.walk(dir)) {
                for (var path:files.sorted(java.util.Comparator.reverseOrder()).toList()) java.nio.file.Files.delete(path);
            }
        }
    }
    private static void run(android.content.Context app,java.nio.file.Path dir,java.util.List<String> args) throws Exception {
        var log=dir.resolve("output").toFile();
        var builder=new ProcessBuilder(args).directory(dir.toFile()).redirectErrorStream(true).redirectOutput(log);
        builder.environment().put("HOME",app.getDataDir().toString());
        builder.environment().put("TMPDIR",dir.toString());
        var p=builder.start();
        try {
            // EVENT_WAIT: guest completion; expiry is a failed acceptance check.
            check(p.waitFor(60,java.util.concurrent.TimeUnit.SECONDS),"guest timeout");
            if (p.exitValue()!=0) throw new AssertionError("guest exit "+p.exitValue()+": "+
                    new String(java.nio.file.Files.readAllBytes(log.toPath()), java.nio.charset.StandardCharsets.UTF_8));
        } finally { p.destroyForcibly(); }
    }
}

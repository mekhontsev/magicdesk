package io.github.mekhontsev.magicdesk;

import android.content.Context;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Packages a private runtime and explicitly copies data; it grants no command-service authority. */
final class GuestApplicationExports {
    static LauncherTarget capture(Context context,GuestEnvironmentCatalog.Entry entry) {
        var execution=new CommandExecution(context,entry.backend());
        if (entry.backend()==DesktopExecBackend.TERMUX) throw new IllegalArgumentException("A Shroot environment is required");
        return new LauncherTarget("environment",entry.store(),"",-1,execution.uid,
                AppProfile.current(context).serialNumber);
    }

    static boolean capsule(Context context, LauncherExportStore.Entry entry) {
        return entry.target().capsule()
                && entry.target().profile()==AppProfile.current(context).serialNumber
                && LauncherExports.signedByUs(context,entry);
    }

    static LauncherExports.Prepared update(Context context, LauncherExportStore.Entry entry,
            OperationResources resources, boolean network) throws Exception {
        var identity=LauncherSigningIdentity.load();
        if (!entry.certificate().equals(identity.fingerprint()) || !capsule(context,entry))
            throw new SecurityException("The selected capsule is no longer installed with this signing key");
        String name=entry.packageName(context.getPackageName());
        var installed=context.getPackageManager().getApplicationInfo(name,0);
        CapsulePackage content;
        try (var apk=new java.util.zip.ZipFile(installed.sourceDir)) {
            content=CapsulePackage.read(apk,entry.target().capsuleType(),context.getPackageName(),entry.label());
        }
        requireActive(resources);
        return new LauncherExports.Prepared(entry,packageApk(context,content,entry,identity,network,resources),null);
    }

    static LauncherExports.Prepared prepare(Context context,LauncherTarget target,OperationResources resources,boolean network) throws Exception {
        if (!target.capsule() || !target.termuxPackage().isEmpty())
            throw new IllegalArgumentException("Invalid environment export");
        LauncherEntries.requireIdentity(context,target);
        CommandExecution execution=null;
        GuestEnvironmentCatalog.Entry source=null;
        if (target.capsuleType()==CapsuleType.LINUX) {
            execution=new CommandExecution(context,target.shellUid()>=10000 ? DesktopExecBackend.APP : DesktopExecBackend.SHELL);
            if (execution.uid!=target.shellUid()) throw new SecurityException("Environment executor changed");
            var environments=GuestEnvironmentCatalog.parse(GuestEnvironmentOperations.read(execution,"","list"),execution.backend);
            source=environments.stream().filter(value -> value.store().equals(target.path())).findFirst()
                    .orElseThrow(() -> new IOException("Linux environment is no longer installed"));
        }
        var identity=LauncherSigningIdentity.load();
        var store=LauncherExports.store(context);
        for (var entry : store.read()) if (entry.target().equals(target) && LauncherExports.installed(context,entry))
            throw new IOException("A capsule was installed during preparation. Select it again.");
        var entry=store.put(target,source==null ? target.path() : source.name(),identity.fingerprint());
        requireActive(resources);
        var content=CapsulePackage.create(target.capsuleType(),context.getPackageName(),source==null ? entry.id() : source.id(),entry.label(),
                icon(context,source==null ? null : GuestAppearance.read(execution,source).logo()));
        var apk=packageApk(context,content,entry,identity,network,resources);
        try {
            requireActive(resources);
            var archive=source==null ? null : backup(context,execution,source,resources);
            return new LauncherExports.Prepared(entry,apk,archive);
        } catch (Exception | Error failure) {
            rollback(apk::discard,failure);
            throw failure;
        }
    }

    static Map<String,Path> libraries(CapsuleType type, Path dir) {
        var files=new java.util.ArrayList<>(GuestRuntimeArtifacts.HOST);
        files.add("libmagicdesk_mksh.so");
        files.add("libmagicdesk_pty_bridge.so");
        if (type==CapsuleType.NATIVE) {
            files.add("libmagicdesk_curl.so");
            files.add("libmagicdesk_ssh.so");
        } else {
            files.addAll(GuestRuntimeArtifacts.LINUX);
            files.add("libmagicdesk_linux_settings.so");
            files.add("libmagicdesk_guest_files.so");
            files.add("libmagicdesk_descriptors.so");
            files.add("libmagicdesk_video.so");
            for (var protocol : GraphicalProtocol.values()) files.add(AndroidWindowEnvironment.helper(protocol));
        }
        var libraries=new LinkedHashMap<String,Path>();
        for (String file : files) libraries.put(file,dir.resolve(file));
        return libraries;
    }

    private static GeneratedContentProvider.Export packageApk(Context context,CapsulePackage content,
            LauncherExportStore.Entry entry,LauncherSigningIdentity identity,
            boolean network,OperationResources resources) throws Exception {
        Path unsigned=Files.createTempFile(context.getCacheDir().toPath(),"capsule-unsigned-",".apk");
        try {
            var files=libraries(content.type(),Path.of(context.getApplicationInfo().nativeLibraryDir));
            var manifest=content.manifest(network);
            try (var template=context.getAssets().open("launcher/guest-template.apk");
                 var overlay=manifest==null ? null : context.getAssets().open("launcher/"+manifest)) {
                String target=entry.packageName(context.getPackageName());
                LauncherApk.assemble(template,LauncherManifest.capsule(target,entry.label(),content.type()),
                        content.icon(),files,content.configuration(),notices(context,content.type()),
                        overlay==null ? null : ByteStreams.readAll(overlay),unsigned);
            }
            requireActive(resources);
            return GeneratedContentProvider.export(context,"Capsule.apk",output -> {
                try { LauncherApk.sign(unsigned,output,identity.key(),identity.certificate()); }
                catch (java.security.GeneralSecurityException e) { throw new IOException("Cannot sign capsule",e); }
                requireActive(resources);
                Files.delete(unsigned);
            });
        } catch (Exception | Error failure) {
            rollback(() -> Files.deleteIfExists(unsigned),failure);
            throw failure;
        }
    }

    private static void rollback(java.io.Closeable release,Throwable failure) {
        try { release.close(); }
        catch (IOException | RuntimeException cleanup) { failure.addSuppressed(cleanup); }
    }

    private static Map<String,byte[]> notices(Context context, CapsuleType type) throws IOException {
        var result=new LinkedHashMap<String,byte[]>();
        for (String directory : java.util.List.of("licenses/guest-images","licenses/mksh","licenses/magicdesk"))
            collectNotices(context,directory,result);
        if (type==CapsuleType.NATIVE) collectNotices(context,"licenses/dropbear",result);
        else for (String directory : java.util.List.of("licenses/dbus",
                "licenses/android-window","licenses/wayland/wayland","licenses/wayland/protocols","licenses/wayland/ffi"))
            collectNotices(context,directory,result);
        try (var input=context.getAssets().open("termux-terminal-emulator/LICENSE")) {
            result.put("assets/licenses/terminal-emulator.txt",ByteStreams.readAll(input));
        }
        result.put("assets/licenses/sources.txt",("MagicDesk: https://github.com/mekhontsev/magicdesk\n"
                +"Build source: "+BuildConfig.SOURCE_ID+"\nShroot: https://github.com/mekhontsev/shroot\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return result;
    }

    private static void collectNotices(Context context,String directory,Map<String,byte[]> result) throws IOException {
        String[] entries=context.getAssets().list(directory);
        if (entries==null || entries.length==0) throw new IOException("Missing runtime licenses: "+directory);
        for (String name : entries) {
            String path=directory+"/"+name;
            String[] children=context.getAssets().list(path);
            if (children!=null && children.length>0) { collectNotices(context,path,result); continue; }
            try (var input=context.getAssets().open(path)) {
                byte[] bytes=ByteStreams.readUpTo(input, 1024*1024+1);
                if (bytes.length>1024*1024) throw new IOException("Runtime notice is too large");
                result.put("assets/"+path,bytes);
            }
        }
    }

    private static byte[] icon(Context context,android.graphics.Bitmap logo) throws IOException {
        return LauncherExportIcon.encode(logo, canvas -> {
            var drawable=context.getDrawable(R.mipmap.ic_launcher).mutate();
            drawable.setBounds(0,0,LauncherExportIcon.SIZE,LauncherExportIcon.SIZE);
            drawable.draw(canvas);
        });
    }

    private static void requireActive(OperationResources resources) throws IOException {
        if (resources.isClosed()) throw new IOException("Export cancelled");
    }

    private static GeneratedContentProvider.Export backup(Context context,CommandExecution execution,GuestEnvironmentCatalog.Entry source,OperationResources resources) throws IOException {
        String file=execution.temporaryDirectory()+"/linux-export-"+java.util.UUID.randomUUID()+".tar.zst";
        GeneratedContentProvider.Export archive=null;
        try {
            try (java.io.Closeable cleanup=() -> removeArchive(execution,file);
                 var owner=resources.reserve(); var session=execution.session("")) {
                owner.attach(session::close);
                requireActive(resources);
                writeBackup(session,source,file);
                execution.requireCurrent();
                archive=GeneratedContentProvider.exportArchive(context,source.name()+".tar.zst",output -> {
                    var copied=session.execute("cat "+ShellCommandLine.quote(file),(bytes,offset,count) -> {
                        requireActive(resources); output.write(bytes,offset,count);
                    });
                    if (copied.exitCode()!=0) throw new IOException(copied.stderr());
                    requireActive(resources);
                });
            }
            return archive;
        } catch (IOException | RuntimeException | Error failure) {
            if (archive!=null) rollback(archive::discard,failure);
            throw failure;
        }
    }

    static void writeBackup(ShellCommandSession session,GuestEnvironmentCatalog.Entry source,String file) throws IOException {
        var result=session.execute(GuestEnvironmentCatalog.storeCommand(source,"backup",file));
        if (result.exitCode()!=0) throw new IOException(result.stderr().isBlank() ? result.output() : result.stderr());
    }

    private static void removeArchive(CommandExecution execution,String file) throws IOException {
        try (var cleanup=execution.session("")) {
            var result=cleanup.execute("rm -f "+ShellCommandLine.quote(file),null);
            if (result.exitCode()!=0) throw new IOException("Cannot remove owned archive: "+result.stderr());
        }
    }
    private GuestApplicationExports() { }
}

package io.github.mekhontsev.magicdesk;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Launcher policy shared by local Termux and offline guest stores. No recursive scan. */
final class FreedesktopIcons {
    static final int BATCH_SIZE=4, MAX_BYTES=128*1024;
    private static final List<String> EXTENSIONS=List.of(".png",".svg",".svgz");
    private static final List<String> COMMON=List.of("96x96/apps","64x64/apps","48x48/apps","128x128/apps",
            "32x32/apps","256x256/apps","192x192/apps","24x24/apps","16x16/apps","512x512/apps","scalable/apps");
    private final ResourceFiles files;
    private final List<String> data, icons;

    FreedesktopIcons(ResourceFiles files,List<String> data,String legacy) {
        this.files=files;
        this.data=data.stream().filter(FreedesktopIcons::absolute).distinct().limit(33).toList();
        var paths=new LinkedHashSet<String>();
        if (absolute(legacy)) paths.add(legacy);
        this.data.forEach(p->paths.add(p+"/icons"));
        this.icons=List.copyOf(paths);
    }

    private static boolean clean(String s) {
        return s!=null && !s.isEmpty() && s.length()<=1024 && s.chars().noneMatch(Character::isISOControl);
    }
    private static boolean absolute(String s) { return clean(s) && s.startsWith("/"); }
    private static boolean segment(String s) { return clean(s) && !s.contains("/") && !s.equals(".") && !s.equals(".."); }
    static boolean valid(String s) { return absolute(s) || segment(s); }
    static FreedesktopIcons guest(String store,GuestEnvironmentLibrary.Images invoke) throws Exception {
        var roots=new ArrayList<String>();
        for (String line:invoke.invoke("application-roots",store).split("\n"))
            if (!line.isEmpty()) roots.add(new String(HexFormat.of().parseHex(line),StandardCharsets.UTF_8));
        return new FreedesktopIcons(ResourceFiles.store(store,invoke),roots,null);
    }

    Map<String,byte[]> resolve(List<String> names) throws Exception { return resolve(names,false); }
    byte[] logo(String name) throws Exception { return segment(name) ? resolve(List.of(name),true).get(name) : null; }
    private Map<String,byte[]> resolve(List<String> names,boolean logo) throws Exception {
        if (names.size()>BATCH_SIZE) throw new IllegalArgumentException("Too many icons");
        var result=new HashMap<String,byte[]>();
        var common=COMMON;
        if (logo) {
            var preferred=new ArrayList<String>();
            for (String size:List.of("192x192","256x256","128x128","96x96","64x64","48x48","32x32","24x24","16x16","scalable"))
                for (String context:List.of("apps","places","categories","emblems")) preferred.add(size+"/"+context);
            common=preferred;
        }
        var paths=new LinkedHashMap<String,List<String>>();
        for (String name:new LinkedHashSet<>(names)) {
            if (!valid(name)) continue;
            var candidates=new ArrayList<String>();
            paths.put(name,candidates);
            if (absolute(name)) { candidates.add(name); continue; }
            var extensions=EXTENSIONS.stream().filter(ext->name.endsWith(ext)).toList();
            boolean explicit=!extensions.isEmpty();
            for (String ext:explicit ? extensions : EXTENSIONS) {
                String file=explicit ? name : name+ext;
                for (String root:icons) {
                    for (String dir:common) candidates.add(root+"/hicolor/"+dir+"/"+file);
                    candidates.add(root+"/"+file);
                }
                for (String root:data) candidates.add(root+"/pixmaps/"+file);
            }
        }
        lookup(paths,result,logo);
        paths.keySet().removeIf(name->absolute(name)||result.containsKey(name));
        if (paths.isEmpty() || icons.isEmpty()) return result;

        var themes=new TreeSet<String>();
        var directories=icons.stream().map(List::of).toList();
        var locations=new LinkedHashMap<String,List<String>>();
        var listings=files.query(true,16384,directories);
        for (int i=0;i<icons.size();i++) if (listings.get(i)!=null)
            for (String name:new String(listings.get(i).data(),StandardCharsets.UTF_8).split("\u0000"))
                if (segment(name) && !name.startsWith(".") && !name.equals("default")) {
                    themes.add(name);
                    locations.computeIfAbsent(name,unused->new ArrayList<>()).add(icons.get(i)+"/"+name);
                }
        // Frontends do not own the desktop session's selected theme. Prefer hicolor, then stable name order.
        themes.remove("hicolor");
        var ordered=new ArrayList<String>();
        if (locations.containsKey("hicolor")) ordered.add("hicolor");
        ordered.addAll(themes.stream().limit(31).toList());
        for (int start=0;start<ordered.size()&&!paths.isEmpty();start+=8) {
            var batch=ordered.subList(start,Math.min(start+8,ordered.size()));
            var indexes=batch.stream().map(theme->locations.get(theme).stream().map(p->p+"/index.theme").toList()).toList();
            var metadata=files.query(false,65536,indexes);
            for (int i=0;i<batch.size()&&!paths.isEmpty();i++) {
                var roots=locations.get(batch.get(i));
                var dirs=metadata.get(i)==null ? List.<String>of() : themeDirectories(metadata.get(i).data());
                if (dirs.isEmpty()) dirs=unindexed(roots);
                int stride=Math.max(16,128/roots.size());
                for (int d=0; d<dirs.size() && !paths.isEmpty(); d+=stride) {
                    for (var e:paths.entrySet()) {
                        var candidates=e.getValue(); candidates.clear();
                        for (String dir:dirs.subList(d,Math.min(d+stride,dirs.size())))
                            for (String root:roots) add(candidates,root+"/"+dir,e.getKey());
                    }
                    lookup(paths,result,logo);
                    paths.keySet().removeIf(result::containsKey);
                }
            }
        }
        return result;
    }
    private List<String> unindexed(List<String> locations) throws Exception {
        var roots=locations.stream().map(List::of).toList();
        var top=new HashSet<String>();
        for (var hit:files.query(true,16384,roots)) if (hit!=null)
            Collections.addAll(top,new String(hit.data(),StandardCharsets.UTF_8).split("\u0000"));
        var dirs=new ArrayList<String>();
        for (String context:List.of("apps","places","categories","preferences","devices","mimetypes","status","emblems","actions"))
            for (String size:List.of("48","64","96","128","scalable","32","256","24","16")) {
                String sub=size.equals("scalable")?size:size+"x"+size;
                if (top.contains(context)) dirs.add(context+"/"+size);
                if (top.contains(sub)) dirs.add(sub+"/"+context);
            }
        return dirs;
    }

    private static List<String> themeDirectories(byte[] bytes) {
        var result=new LinkedHashSet<String>();
        boolean header=false;
        for (String line:new String(bytes,StandardCharsets.UTF_8).split("\n")) {
            line=line.trim();
            if (line.startsWith("[")) { header=line.equals("[Icon Theme]"); continue; }
            int eq=line.indexOf('=');
            if (!header || eq<0 || !(line.substring(0,eq).trim().equals("Directories")
                    || line.substring(0,eq).trim().equals("ScaledDirectories"))) continue;
            for (String dir:line.substring(eq+1).split(",")) {
                dir=dir.trim();
                if (dir.length()<=128 && Arrays.stream(dir.split("/",-1)).allMatch(FreedesktopIcons::segment))
                    result.add(dir);
            }
        }
        return result.stream().sorted(Comparator.comparingInt(d->d.contains("apps")?0:1)).limit(512).toList();
    }
    private static void add(List<String> candidates,String dir,String name) {
        if (EXTENSIONS.stream().anyMatch(name::endsWith)) candidates.add(dir+"/"+name);
        else for (String ext:EXTENSIONS) candidates.add(dir+"/"+name+ext);
    }
    private void lookup(Map<String,List<String>> paths,Map<String,byte[]> result,boolean logo) throws Exception {
        var positions=new HashMap<String,Integer>();
        for (;;) {
            var groups=new ArrayList<List<String>>();
            var keys=new ArrayList<String>();
            for (var e:paths.entrySet()) {
                int start=positions.getOrDefault(e.getKey(),0), end=start, chars=0;
                if (result.containsKey(e.getKey()) || start>=e.getValue().size()) continue;
                while (end<e.getValue().size() && chars<8192 && end-start<128) chars+=e.getValue().get(end++).length()+1;
                keys.add(e.getKey()); groups.add(e.getValue().subList(start,end)); positions.put(e.getKey(),end);
            }
            if (keys.isEmpty()) return;
            var hits=files.query(false,logo ? MAX_BYTES : 96*1024,groups);
            for (int i=0;i<keys.size();i++) {
                var hit=hits.get(i);
                if (hit==null) continue;
                String key=keys.get(i);
                var format=IconArtwork.format(hit.data());
                if (format!=null && (logo || format!=IconArtwork.Format.PNG || hit.data().length<=16384))
                    result.put(key,hit.data());
                else positions.put(key,positions.get(key)-groups.get(i).size()+hit.index()+1);
            }
        }
    }
}

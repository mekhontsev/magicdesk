package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class HardwareKeyboardLayoutCommandTest {
    @Test public void startupUsesCurrentLayoutRatherThanTheFirstConfiguredLanguage() throws Exception {
        verify("""
                current = 1;
                Result result = execute("sync");
                check(result.descriptor.equals("de"), "startup selected another language");
                check(result.code.equals("DE"), "startup label disagrees with Android");
                check(switches == 0, "startup switched the IME");
                check(applied.equals(List.of("de", "de")), "keyboards did not share the live selection");
                """);
    }

    @Test public void startupAlsoKeepsCurrentEnglish() throws Exception {
        verify("""
                Result result = execute("sync");
                check(result.descriptor.equals("en") && result.code.equals("EN"), "English was not preserved");
                check(switches == 0, "startup switched the IME");
                """);
    }

    @Test public void firstShortcutSwitchesLanguageEvenAcrossDuplicateImes() throws Exception {
        verify("""
                current = 1;
                Result result = execute("next");
                check(result.code.equals("EN"), "first shortcut only resynchronized the current language");
                check(switches == 2, "did not skip the duplicate-language IME");
                check(applied.equals(List.of("en", "en")), "applied an intermediate language");
                """);
    }

    @Test public void englishShortcutStopsAtTheFirstDifferentLanguage() throws Exception {
        verify("""
                Result result = execute("next");
                check(result.code.equals("DE"), "shortcut skipped the target language");
                check(switches == 1, "shortcut performed another unnecessary switch");
                """);
    }

    @Test public void unresolvableSubtypeDoesNotGuessAnotherLanguage() throws Exception {
        verify("""
                current = 1;
                missingSubtype = true;
                try {
                    execute("sync");
                    throw new AssertionError("unresolved subtype was silently replaced");
                } catch (IllegalStateException expected) {
                    check(expected.getMessage().contains("current input method subtype"), "wrong failure");
                }
                check(applied.isEmpty() && switches == 0, "unknown state changed Android input");
                """);
    }

    @Test public void missingKeyboardDoesNotReadOrSwitchTheIme() throws Exception {
        verify("""
                keyboards.clear();
                check(execute("sync").descriptor == null, "missing keyboard reported a layout");
                check(imeReads == 0 && switches == 0, "no-keyboard refresh touched the IME");
                """);
    }

    @Test public void aSystemSwitchThatDoesNotAdvanceRemainsBounded() throws Exception {
        verify("""
                current = 1;
                stalledSwitch = true;
                Result result = execute("next");
                check(switches == states.size(), "unbounded IME switching");
                check(result.code.equals("DE"), "published a language Android did not select");
                """);
    }

    @Test public void explicitSelectionUsesTheSameAndroidCycleAndOnlyAppliesTheTarget() throws Exception {
        verify("""
                current = 1;
                Result result = executeSelection("select", "en");
                check(result.code.equals("EN") && switches == 2, "did not reach the requested layout");
                check(applied.equals(List.of("en", "en")), "applied an intermediate layout");
                """);
    }

    @Test public void selectingCurrentLayoutDoesNotCycleTheIme() throws Exception {
        verify("""
                Result result = executeSelection("select", "en");
                check(result.code.equals("EN") && switches == 0, "current layout was switched away");
                """);
    }

    @Test public void staleMenuSelectionDoesNotChangeInput() throws Exception {
        verify("""
                try { executeSelection("select", "removed"); throw new AssertionError("stale choice accepted"); }
                catch (IllegalArgumentException expected) { }
                check(switches == 0 && applied.isEmpty(), "stale choice changed Android input");
                """);
    }

    @Test public void failedExplicitSelectionIsBoundedAndDoesNotReportSuccess() throws Exception {
        verify("""
                stalledSwitch = true;
                try { executeSelection("select", "de"); throw new AssertionError("unapplied choice succeeded"); }
                catch (IllegalStateException expected) { }
                check(switches == states.size() && applied.isEmpty(), "failed selection not bounded");
                """);
    }

    @Test public void openingChoicesOnlyReadsAndroidState() throws Exception {
        verify("""
                current = 1;
                var value = snapshot();
                check(value.physicalDevices() == 2 && value.choices().size() == 2, "incorrect choices");
                check(value.choices().stream().filter(choice -> choice.selected())
                        .map(choice -> choice.descriptor()).toList().equals(List.of("de")),
                        "selection does not match the current layout");
                check(switches == 0 && applied.isEmpty(), "opening menu changed Android input");
                """);
    }

    @Test public void missingKeyboardProducesAnEmptyReadOnlyCatalog() throws Exception {
        verify("""
                keyboards.clear();
                check(snapshot().choices().isEmpty(), "phantom keyboard choices");
                check(imeReads == 0 && switches == 0 && applied.isEmpty(), "query without keyboard changed state");
                """);
    }

    @Test public void everyFrameworkReadUsesTheSuppliedProfileIncludingDescriptorFallback() throws Exception {
        RuntimeSourceFixture.verify("""
            static class android { static class os { static class Build { static class VERSION { static int SDK_INT; } } } }
            record InputMethodInfo(String getId) {}
            static class InputMethodSubtype {
                String getPhysicalKeyboardHintLayoutType() {
                    check(android.os.Build.VERSION.SDK_INT >= 34, "unavailable physical keyboard hint");
                    return "";
                }
            }
            static class InputDevice {}
            record ImeSubtypeState(InputMethodInfo inputMethod, InputMethodSubtype subtype) {}
            record ImeState(InputMethodInfo ime, InputMethodSubtype subtype, List<ImeSubtypeState> layoutMappings) {}
            record ResolvedLayout(String descriptor,String label,List<Locale> locales) {}
            record LayoutInfo(String descriptor,String label,Locale locale,InputMethodInfo ime,InputMethodSubtype subtype) {}
            static List<String> reads=new ArrayList<>();
            static int profile;
            static void read(String op,int id) {check(id==profile,op+" addressed "+id);reads.add(op);}
            static class FrameworkInputMethodCatalogApi {
                InputMethodInfo currentInputMethod(int id){read("ime",id);return new InputMethodInfo("current");}
                InputMethodSubtype currentSubtype(int id){read("current",id);return new InputMethodSubtype();}
                List<InputMethodInfo> enabled(int id){read("enabled",id);return List.of(new InputMethodInfo("second"));}
                List<InputMethodSubtype> enabledSubtypes(String ime,int id){read("subtypes",id);return List.of(new InputMethodSubtype());}
            }
            static class FrameworkKeyboardLayoutApi {
                List<ResolvedLayout> layouts(InputDevice d,int id,InputMethodInfo i,InputMethodSubtype s){
                    read("layouts",id);return List.of(new ResolvedLayout("en","English",List.of(Locale.US)));}
                String selectedDescriptor(InputDevice d,int id,InputMethodInfo i,InputMethodSubtype s){
                    read("fallback",id);return "en";}
            }
            static void addSubtypeMapping(List<ImeSubtypeState> m,Set<String> seen,InputMethodInfo i,InputMethodSubtype s){
                m.add(new ImeSubtypeState(i,s));}
            static Locale localeOf(InputMethodSubtype s){return null;}
            static Locale preferredLocale(InputMethodSubtype s,List<Locale> l){return l.get(0);}
            static ResolvedLayout findBestLayout(List<ResolvedLayout> l,Locale locale,String type){return null;}
            public static void verify() throws Exception {
                for (int sdk : new int[]{30, 34}) for (int id : new int[]{0,12}) {
                    android.os.Build.VERSION.SDK_INT = sdk;
                    profile=id;reads.clear();
                    var ime=getImeState(new FrameworkInputMethodCatalogApi(),id);
                    var list=resolveConfiguredLayouts(new FrameworkKeyboardLayoutApi(),new InputDevice(),ime,id);
                    check(list.size()==1 && reads.equals(List.of("ime","current","enabled","subtypes",
                        "layouts","fallback","layouts","fallback")),"incomplete path: "+reads);
                }
            }
            """ + RuntimeSourceFixture.methods("HardwareKeyboardLayoutCommand","getImeState","resolveConfiguredLayouts",
                        "findResolvedLayout"));
    }

    private static void verify(final String scenario) throws Exception {
        final String methods = RuntimeSourceFixture.methods(
                "HardwareKeyboardLayoutCommand", "executeSelection", "snapshot", "findSubtypeIndex");
        RuntimeSourceFixture.verify("io.github.mekhontsev.magicdesk", """
                static class InputDevice {}
                record HardwareKeyboardLayouts(int physicalDevices, List<Choice> choices) {
                    record Choice(String descriptor, String label, boolean selected) {}
                }
                static class InputMethodSubtype {
                    final String descriptor;
                    InputMethodSubtype(String value) { descriptor = value; }
                }
                static class ImeState {
                    final String imeId;
                    final InputMethodSubtype currentSubtype;
                    final List<Integer> layoutMappings = List.of(0, 1, 2);
                    ImeState(String id, String descriptor) {
                        imeId = id; currentSubtype = new InputMethodSubtype(descriptor);
                    }
                }
                static class Display { static final int DEFAULT_DISPLAY = 0; }
                static class FrameworkInputMethodCatalogApi {
                    void switchSubtype(int displayId) {
                        check(displayId == 0, "IME switch display changed");
                        switches++;
                        if (!stalledSwitch) current = (current + 1) % states.size();
                    }
                }
                static class FrameworkKeyboardLayoutApi {
                    void apply(InputDevice keyboard, int userId, String ime,
                            InputMethodSubtype subtype, String descriptor) {
                        check(userId == 12, "layout applied outside client profile: " + userId);
                        check(subtype == states.get(current).currentSubtype, "applied non-current subtype");
                        applied.add(descriptor);
                    }
                }
                public static class LayoutInfo implements KeyboardLayoutPolicy.Layout {
                    final String descriptor, label, inputMethod;
                    final InputMethodSubtype subtype;
                    LayoutInfo(ImeState state) {
                        subtype = state.currentSubtype;
                        descriptor = label = subtype.descriptor;
                        inputMethod = state.imeId;
                    }
                    public String descriptor() { return descriptor; }
                    public Locale locale() { return Locale.forLanguageTag(descriptor); }
                }
                static class Result {
                    final String descriptor, code;
                    Result(String descriptor, String code, String name, int devices, int layouts, String ime) {
                        this.descriptor = descriptor; this.code = code;
                    }
                    static Result noExternalKeyboard() { return new Result(null,null,null,0,0,null); }
                }
                static List<InputDevice> keyboards = new ArrayList<>(List.of(new InputDevice(), new InputDevice()));
                static List<ImeState> states = List.of(new ImeState("ime-a", "en"),
                        new ImeState("ime-b", "de"), new ImeState("ime-a", "de"));
                static List<String> applied = new ArrayList<>();
                static int current, switches, imeReads;
                static boolean missingSubtype, stalledSwitch;
                static List<InputDevice> getExternalAlphabeticKeyboards() { return keyboards; }
                static Result execute(String mode) throws Exception { return executeSelection(mode, null, 12); }
                static Result executeSelection(String mode,String descriptor) throws Exception {
                    return executeSelection(mode, descriptor, 12);
                }
                static HardwareKeyboardLayouts snapshot() throws Exception { return snapshot(12); }
                static ImeState getImeState(FrameworkInputMethodCatalogApi api,int user) {
                    check(user==12,"IME read outside client profile"); imeReads++; return states.get(current);
                }
                static List<LayoutInfo> resolveConfiguredLayouts(FrameworkKeyboardLayoutApi api,
                        InputDevice keyboard, ImeState state, int user) {
                    check(user==12, "layout query outside client profile");
                    Map<String, LayoutInfo> layouts = new LinkedHashMap<>();
                    if (!missingSubtype) layouts.put(state.currentSubtype.descriptor, new LayoutInfo(state));
                    for (ImeState enabled : states) {
                        if (!missingSubtype || enabled.currentSubtype.descriptor.equals("en"))
                            layouts.putIfAbsent(enabled.currentSubtype.descriptor, new LayoutInfo(enabled));
                    }
                    return new ArrayList<>(layouts.values());
                }
                public static void verify() throws Exception {
                """ + scenario + "}\n" + methods, "KeyboardLayoutPolicy");
    }
}

package io.github.mekhontsev.magicdesk;

/** Read-only catalog command executed in the selected Termux environment. */
final class TermuxApplicationCommand {
    static String create() {
        return scan(TermuxDesktopEntries.DIRECTORIES, "\"$PREFIX/share/$kind\"");
    }

    static String proot(LinuxLaunchRecipe.Environment environment) {
        if (environment.kind() != LinuxLaunchRecipe.Kind.PROOT) throw new IllegalArgumentException("Expected PRoot");
        // Resolve paths, symlinks and TryExec inside the selected guest, never against Android.
        String command = scan("data_home=\"${XDG_DATA_HOME:-$HOME/.local/share}\"; user_directory=\n",
                "\"/usr/local/share/$kind\" \"/usr/share/$kind\"");
        return "exec proot-distro login --isolated " + ShellCommandLine.quote(environment.target())
                + " -- /bin/bash --noprofile --norc -c " + ShellCommandLine.quote(command);
    }

    private static String scan(String directories, String systemRoots) {
        // Follow file links, not linked subdirectories; keep launcher paths for XDG overrides.
        // NUL-safe paths and base64 records; END detects truncated plugin output.
        return "set -e\ncount=0; total=0\n"
                + directories
                + "try_exec=$'(^|\\n)TryExec=([^\\n]*)'\n"
                + "for kind in applications xsessions wayland-sessions; do\n"
                + "for directory in \"$data_home/$kind\" " + systemRoots + "; do\n"
                + " [ -d \"$directory\" ] || continue\n"
                + " while IFS= read -r -d '' file; do\n"
                + "  [ -f \"$file\" ] && [ -r \"$file\" ] || continue\n"
                + "  size=$(wc -c < \"$file\"); [ \"$size\" -le 65536 ] || continue\n"
                + "  entry=$(LC_ALL=C awk '{sub(/\\r$/, \"\")} /^\\[/{section=($0==\"[Desktop Entry]\");next} section && /^(Type|Name|Icon|Exec|TryExec|Path|Terminal|Hidden|NoDisplay|MimeType|StartupWMClass|X-MagicDesk-Graphics|X-MagicDesk-KeyboardDirectory|X-MagicDesk-GraphicsMode|X-MagicDesk-FileEnvironment|X-MagicDesk-Shroot(Binding|Store|Command|User|Directory|Bridge))=/{print}' \"$file\")\n"
                // TryExec is a single program, not a command. Keep a tombstone for XDG overrides.
                + "  if [[ $entry =~ $try_exec ]]; then\n"
                + "    program=${BASH_REMATCH[2]}\n"
                + "    [[ $program != */* || $program = /* ]] && type -P -- \"$program\" >/dev/null || entry=Hidden=true\n"
                + "  fi\n"
                + "  size=${#entry}; count=$((count+1)); total=$((total+size)); [ \"$count\" -le 256 ] && [ \"$total\" -le 65536 ] || exit 1\n"
                + "  printf '%s\\0%s' \"$directory\" \"${file#\"$directory\"/}\" | base64 -w 0; printf '\\t'\n"
                + "  { printf '[Desktop Entry]\\n%s\\n' \"$entry\"\n"
                + "    if [ \"${file%/*}\" = \"$user_directory\" ] && [ ! -L \"$file\" ]; then\n"
                + "      case \"${file##*/}\" in magicdesk-*.desktop) printf 'X-MagicDesk-UserShortcut=true\\n';; esac\n"
                + "    fi\n"
                + "  } | base64 -w 0; printf '\\n'\n"
                + " done < <(find -H \"$directory\" \\( -type f -o -type l \\) -name '*.desktop' -print0)\n"
                + "done\ndone\nprintf 'END\\n'\n";
    }

    private TermuxApplicationCommand() { }
}

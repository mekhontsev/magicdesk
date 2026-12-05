"""Check the generated worker identities for MagicDesk's debug-only profiles."""

import re
import subprocess
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
GENERATED = ROOT / "app/build/generated/source/buildConfig"


def generate(platform="", framework=""):
    subprocess.run([
        str(ROOT / "gradlew"), "-q",
        ":app:generateDebugBuildConfig", ":app:generateReleaseBuildConfig",
        f"-PMAGICDESK_PLATFORM_OVERRIDE={platform}", f"-PMAGICDESK_FRAMEWORK_OVERRIDE={framework}",
    ], cwd=ROOT, check=True)


def identity(variant, platform="", framework=""):
    config = GENERATED / variant / "io/github/mekhontsev/magicdesk/BuildConfig.java"
    fields = dict(re.findall(r'public static final String (\w+) = "([^"]*)";', config.read_text()))
    if (fields["PLATFORM_OVERRIDE"], fields["FRAMEWORK_OVERRIDE"]) != (platform, framework):
        raise ValueError(f"{variant} generated the wrong effective runtime profile")
    digest = fields["SOURCE_ID"]
    if not re.fullmatch(r"[a-f0-9]{64}", digest):
        raise ValueError(f"invalid worker identity in {config}")
    return digest


def main():
    generate()
    release = identity("release")
    plain = identity("debug")
    ids = {release, plain}
    try:
        for platform, framework in [("android", ""), ("", "android15"), ("android", "android15")]:
            generate(platform, framework)
            ids.add(identity("debug", platform, framework))
            if identity("release") != release:
                raise ValueError("debug override changed release identity")
    finally:
        generate()
    if identity("debug") != plain or len(ids) != 5:
        raise ValueError("worker identity was unstable or shared across runtime profiles")
    print("Five distinct build profiles; release stable and default debug restored.")


if __name__ == "__main__":
    main()

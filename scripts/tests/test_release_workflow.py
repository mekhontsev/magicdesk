import importlib.util
import io
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import textwrap
import unittest
import zipfile


ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("verify_version", ROOT / "scripts/verify-version.py")
versions = importlib.util.module_from_spec(spec)
spec.loader.exec_module(versions)


class VersionChannelTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.repo = Path(temporary.name)
        self.git("init", "-q", "-b", "main")
        self.git("config", "user.name", "Version fixture")
        self.git("config", "user.email", "version@example.invalid")
        self.git("config", "commit.gpgsign", "false")
        self.git("config", "tag.gpgsign", "false")
        self.write_version("2.1", 219)
        self.commit()
        self.git("tag", "v2.1")
        self.git("update-ref", "refs/remotes/origin/main", "HEAD")

    def git(self, *arguments):
        return subprocess.check_output(["git", "-C", str(self.repo), *arguments],
                                       text=True, stderr=subprocess.PIPE).strip()

    def write_version(self, name, code):
        (self.repo / "gradle.properties").write_text(
            f"magicDeskVersionName={name}\nmagicDeskVersionCode={code}\n", encoding="utf-8")

    def commit(self):
        self.git("add", ".")
        self.git("commit", "-qm", "fixture")

    def prepare_release(self):
        self.write_version("2.1.1", 220)
        self.commit()
        self.git("tag", "-a", "v2.1.1", "-m", "release")
        self.git("update-ref", "refs/remotes/origin/main", "HEAD")

    def test_main_can_match_latest_release(self):
        self.assertIn("main: 2.1 (219)", versions.verify(self.repo, "main"))

    def test_develop_must_advance_after_release(self):
        with self.assertRaisesRegex(ValueError, "must be newer"):
            versions.verify(self.repo, "develop")

    def test_next_version_can_integrate_into_main(self):
        self.write_version("2.1.1", 220)
        for channel in ("develop", "main"):
            self.assertIn("2.1.1 (220)", versions.verify(self.repo, channel))

    def test_same_version_cannot_change_code(self):
        self.write_version("2.1", 220)
        with self.assertRaisesRegex(ValueError, "retain its versionCode"):
            versions.verify(self.repo, "main")

    def test_next_version_requires_higher_code(self):
        for code in (218, 219):
            self.write_version("2.1.1", code)
            with self.assertRaisesRegex(ValueError, "must be greater"):
                versions.verify(self.repo, "develop")

    def test_rejects_version_rollback(self):
        self.write_version("2.0.9", 220)
        with self.assertRaisesRegex(ValueError, "must be at least"):
            versions.verify(self.repo, "main")

    def test_rolling_and_prerelease_tags_are_not_release_baselines(self):
        self.git("tag", "development")
        self.git("tag", "v9.0.0-rc1")
        self.write_version("2.1.1", 220)
        self.assertIn("baseline v2.1", versions.verify(self.repo, "develop"))

    def test_numeric_version_order(self):
        self.write_version("2.9", 230)
        self.commit()
        self.git("tag", "v2.9")
        self.write_version("2.10.0", 231)
        self.assertIn("baseline v2.9", versions.verify(self.repo, "develop"))

    def test_revision_release_and_next_cycle(self):
        self.write_version("2.1.0.1", 220)
        self.commit()
        self.git("tag", "v2.1.0.1")
        self.git("update-ref", "refs/remotes/origin/main", "HEAD")
        self.assertIn("baseline v2.1", versions.verify(self.repo, "release", "v2.1.0.1"))
        self.assertIn("main: 2.1.0.1 (220)", versions.verify(self.repo, "main"))
        self.git("switch", "-qc", "develop")
        result = self.run_next_version("2.1.0.2", "221")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("baseline v2.1.0.1 (220)", versions.verify(self.repo, "develop"))

    def test_revision_versions_compare_numerically(self):
        self.write_version("2.1.0.9", 220)
        self.commit()
        self.git("tag", "v2.1.0.9")
        for name in ("2.1.0.10", "2.1.1"):
            with self.subTest(name=name):
                self.write_version(name, 221)
                self.assertIn("baseline v2.1.0.9", versions.verify(self.repo, "develop"))
        self.write_version("2.1.0.8", 221)
        with self.assertRaisesRegex(ValueError, "must be newer"):
            versions.verify(self.repo, "develop")

    def test_omitted_zero_components_do_not_advance_version(self):
        for name in ("2.1.0", "2.1.0.0"):
            with self.subTest(name=name):
                self.write_version(name, 219)
                self.assertIn("baseline v2.1", versions.verify(self.repo, "main"))
                with self.assertRaisesRegex(ValueError, "must be newer"):
                    versions.verify(self.repo, "develop")

    def test_release_tag_on_main(self):
        self.prepare_release()
        self.assertIn("baseline v2.1", versions.verify(self.repo, "release", "v2.1.1"))
        self.assertIn("baseline v2.1.1", versions.verify(self.repo, "main"))

    def test_release_rejects_unmerged_commit(self):
        self.write_version("2.1.1", 220)
        self.commit()
        self.git("tag", "v2.1.1")
        with self.assertRaisesRegex(ValueError, "must belong to main"):
            versions.verify(self.repo, "release", "v2.1.1")

    def test_release_rejects_wrong_version_tag(self):
        self.prepare_release()
        with self.assertRaisesRegex(ValueError, "Release tag must be v2.1.1"):
            versions.verify(self.repo, "release", "v2.2")

    def test_release_rejects_wrong_tag_commit(self):
        self.prepare_release()
        (self.repo / "later.txt").write_text("later", encoding="utf-8")
        self.commit()
        self.git("update-ref", "refs/remotes/origin/main", "HEAD")
        with self.assertRaisesRegex(ValueError, "must point to the checked-out commit"):
            versions.verify(self.repo, "release", "v2.1.1")

    def test_manual_release_can_build_existing_main_version(self):
        self.assertIn("release: 2.1 (219)", versions.verify(self.repo, "release"))

    def test_legacy_release_code(self):
        (self.repo / "gradle.properties").unlink()
        (self.repo / "app").mkdir()
        (self.repo / "app/build.gradle").write_text("versionCode 220\n", encoding="utf-8")
        self.commit()
        self.git("tag", "v2.1.1")
        self.write_version("2.1.2", 221)
        self.assertIn("v2.1.1 (220)", versions.verify(self.repo, "develop"))

    def test_missing_release_history_fails(self):
        self.git("tag", "-d", "v2.1")
        with self.assertRaisesRegex(ValueError, "complete tag history"):
            versions.verify(self.repo, "main")

    def test_invalid_properties(self):
        for name, code in (("bad", 220), ("2.1.0.1.1", 220), ("2.1.0.", 220),
                           ("2.1.1", 0), ("2.1.1", 2147483648)):
            with self.subTest(name=name, code=code):
                self.write_version(name, code)
                with self.assertRaises(ValueError):
                    versions.verify(self.repo, "develop")

    def test_unknown_channel_and_misplaced_tag(self):
        with self.assertRaisesRegex(ValueError, "Unknown channel"):
            versions.verify(self.repo, "other")
        with self.assertRaisesRegex(ValueError, "requires the release channel"):
            versions.verify(self.repo, "main", "v2.1")

    def run_next_version(self, name="2.1.1", code="220"):
        scripts = self.repo / "scripts"
        scripts.mkdir(exist_ok=True)
        shutil.copyfile(ROOT / "scripts/start-next-version.sh", scripts / "start-next-version.sh")
        shutil.copyfile(ROOT / "scripts/verify-version.py", scripts / "verify-version.py")
        return subprocess.run(["sh", str(scripts / "start-next-version.sh"), name, code],
                              text=True, capture_output=True, check=False)

    def test_next_cycle_only_changes_develop(self):
        original = (self.repo / "gradle.properties").read_bytes()
        result = self.run_next_version()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("on develop", result.stderr)
        self.assertEqual(original, (self.repo / "gradle.properties").read_bytes())
        self.git("switch", "-qc", "develop")
        result = self.run_next_version()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("develop: 2.1.1 (220)", versions.verify(self.repo, "develop"))

    def test_local_preparation_rejects_equal_versions_and_invalid_arguments_without_edits(self):
        self.git("switch", "-qc", "develop")
        original = (self.repo / "gradle.properties").read_bytes()
        for name, code in (("2.1.0", "220"), ("2.1.0.0", "220"),
                           ("2.2\nignored", "220"), ("2.2", "2147483648"),
                           ("2.2", "2_20"), ("2.2", "219")):
            with self.subTest(name=name, code=code):
                result = self.run_next_version(name, code)
                self.assertNotEqual(0, result.returncode)
                self.assertEqual(original, (self.repo / "gradle.properties").read_bytes())
                self.assertFalse((self.repo / "docs/releases").exists())

    def test_next_cycle_rejects_detached_head(self):
        self.git("checkout", "-q", "--detach")
        result = self.run_next_version()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("detached HEAD", result.stderr)

    def test_next_cycle_accepts_major_minor_version(self):
        self.git("switch", "-qc", "develop")
        result = self.run_next_version("2.3", "220")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("develop: 2.3 (220)", versions.verify(self.repo, "develop"))
        self.assertEqual("# MagicDesk 2.3\n",
                         (self.repo / "docs/releases/2.3.md").read_text(encoding="utf-8"))

    def test_next_cycle_preserves_prepared_notes(self):
        self.git("switch", "-qc", "develop")
        notes = self.repo / "docs/releases/2.3.md"
        notes.parent.mkdir(parents=True)
        contents = "# MagicDesk 2.3\n\n- Prepared release notes.\n"
        notes.write_text(contents, encoding="utf-8")
        result = self.run_next_version("2.3", "220")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(contents, notes.read_text(encoding="utf-8"))


class WorkflowBoundaryTest(unittest.TestCase):
    def test_shared_linux_modules_have_standard_verification_gates(self):
        development = (ROOT / "build.gradle").read_text(encoding="utf-8")
        workflow = (ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        for module in ("terminal-runtime", "connection-runtime", "guest-template"):
            with self.subTest(module=module):
                self.assertIn(f"':{module}:testDebugUnitTest'", development)
                self.assertIn(f"':{module}:lintDebug'", development)
                self.assertEqual(workflow.count(f":{module}:lintRelease"), 2)

    def test_linux_build_owns_verification_and_publication(self):
        workflow = (ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        build, publish = workflow.split("  publish-development:\n", 1)
        self.assertIn("    runs-on: ubuntu-24.04", build)
        self.assertIn("    needs:\n      - build\n    runs-on:", publish)
        self.assertNotIn("windows-smoke", workflow)
        self.assertNotIn("shell: pwsh", workflow)
        self.assertIn('build="$RUNNER_TEMP/mksh build with spaces"', build)
        self.assertIn('cmake --build "$build" --parallel 2', build)
        self.assertIn("run: ./gradlew --no-daemon verifyDevelopment", build)
        self.assertIn(":wayland-runtime:exportRuntime :audio-runtime:exportRuntime", build)
        self.assertNotIn("gh run download", build)

    def test_development_notes_come_from_verified_source_artifact(self):
        workflow = (ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        step = workflow.split("      - name: Prepare stable development assets\n", 1)[1].split("      - name:", 1)[0]
        script = textwrap.dedent(step.split("        run: |\n", 1)[1])
        shroot = "1234567890" * 4
        for base_version, present, embedded in (("2.3", True, shroot[:7]), ("2.3.0.1", True, shroot[:7]),
                                                ("2.3", False, shroot[:7]), ("2.3", True, "badcafe")):
            with self.subTest(base_version=base_version, present=present, embedded=embedded), \
                    tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                download = root / "download"
                download.mkdir()
                version = base_version + "-dev.17.abcdef0"
                apk = download / f"MagicDesk-{version}.apk"
                with zipfile.ZipFile(apk, "w") as package:
                    package.writestr("lib/arm64-v8a/libshroot_cli.so", f"\x001.2.0+dev.g{embedded}\x00")
                contents = f"# MagicDesk {base_version}\n\n- Implemented changes.\n"
                with tarfile.open(download / "MagicDesk-source.tar.gz", "w:gz") as archive:
                    revisions = f"MagicDesk/native/shroot/ {shroot}\n".encode()
                    member = tarfile.TarInfo("MagicDesk/SOURCE_REVISIONS.txt")
                    member.size = len(revisions)
                    archive.addfile(member, io.BytesIO(revisions))
                    if present:
                        body = contents.encode("utf-8")
                        member = tarfile.TarInfo(f"MagicDesk/docs/releases/{base_version}.md")
                        member.size = len(body)
                        archive.addfile(member, io.BytesIO(body))
                environment = os.environ | {
                    "GITHUB_SHA": "abcdef0123456789",
                    "GITHUB_RUN_ID": "123",
                    "GITHUB_RUN_NUMBER": "17",
                    "GITHUB_SERVER_URL": "https://github.com",
                    "GITHUB_REPOSITORY": "fixture/magicdesk",
                    "GITHUB_OUTPUT": str(root / "output"),
                }
                result = subprocess.run(["bash", "-e", "-o", "pipefail", "-c", script],
                                        cwd=root, env=environment, text=True, capture_output=True)
                if not present or embedded != shroot[:7]:
                    self.assertNotEqual(0, result.returncode)
                    self.assertFalse((root / "output").exists())
                    if embedded != shroot[:7]:
                        self.assertIn("Bundled Shroot does not match", result.stdout)
                    continue
                self.assertEqual(0, result.returncode, result.stderr)
                notes = (root / "development-notes.md").read_text(encoding="utf-8")
                self.assertIn("preliminary", notes)
                self.assertIn(version, notes)
                self.assertTrue(notes.endswith(contents))
                self.assertIn(f"/shroot/commit/{shroot}", notes)
                self.assertIn(f"shroot={shroot}\n", (root / "dist/BUILD.txt").read_text())
                self.assertEqual(apk.read_bytes(), (root / "dist/MagicDesk-development.apk").read_bytes())

    def test_development_publication_uses_only_develop(self):
        workflow = (ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        publish = workflow.split("  publish-development:\n", 1)[1]
        self.assertIn("github.event_name == 'push' && github.ref == 'refs/heads/develop'", publish)
        self.assertIn("magicdesk-develop-$GITHUB_RUN_NUMBER", publish)
        self.assertIn("tag=development", publish)
        self.assertNotIn("paths-ignore:", workflow)
        self.assertIn("VERSION_CHANNEL: ${{ github.base_ref || github.ref_name }}", workflow)
        self.assertNotIn("pull_request_target:", workflow)

    def test_release_promotes_only_verified_main_artifacts(self):
        workflow = (ROOT / ".github/workflows/release.yml").read_text(encoding="utf-8")
        self.assertLess(workflow.index("Verify release origin and version"),
                        workflow.index("Download verified main artifacts"))
        self.assertIn("fetch-depth: 0", workflow)
        self.assertIn("scripts/verify-version.py --channel release", workflow)
        self.assertLess(workflow.index("Require successful main CI"),
                        workflow.index("Download verified main artifacts"))
        self.assertIn('-f branch=main -f head_sha="$GITHUB_SHA" -f event=push', workflow)
        self.assertIn('-f status=success', workflow)
        self.assertIn('--name "magicdesk-main-$CI_RUN_NUMBER"', workflow)
        self.assertIn('download/BUILD.txt)" = "$GITHUB_SHA"', workflow)
        self.assertIn('download/BUILD.txt)" = "$CI_RUN_ID"', workflow)
        self.assertIn('sha256sum --check SHA256SUMS', workflow)
        self.assertIn('test "$app_version" = "$version"', workflow)
        self.assertIn('test "$app_code" = "$version_code"', workflow)
        self.assertIn('apksigner" verify --verbose', workflow)
        self.assertLess(workflow.index("Verify signature and APK boundaries"),
                        workflow.index("Publish GitHub release"))
        self.assertNotIn('gradlew', workflow)
        self.assertNotIn('secrets.MAGICDESK_RELEASE_', workflow)
        self.assertIn('cancel-in-progress: false', workflow)

    def test_main_build_has_release_version_and_develop_has_suffix(self):
        workflow = (ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8")
        signed = workflow.split("      - name: Lint and build signed APKs\n", 1)[1].split("      - name:", 1)[0]
        self.assertIn('version_args=()', signed)
        self.assertIn('if [[ "$GITHUB_REF" == refs/heads/develop ]]; then', signed)
        self.assertIn('version_args=(-PMAGICDESK_VERSION_SUFFIX=', signed)
        self.assertIn('"${version_args[@]}"', signed)


if __name__ == "__main__":
    unittest.main()

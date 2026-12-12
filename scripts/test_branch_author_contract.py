"""Independent branch-author data/CLI contract regression; no Android device needed.

Python 3.10+ and Pillow: python scripts/test_branch_author_contract.py -v
Production assets and the CLI are read-only inputs. Every CLI invocation targets
an isolated copy under the repository's parent directory with --assets-dir.
Normal CLI paths run as subprocesses; parser/validators/encoder are never mocked
or reused as the test oracle. One separately labeled failure probe imports the
real append function and injects only an os.replace failure at the commit point.
No Gradle, downloads, git writes or app launch. Canvas rendering, touch routing
and device lifecycle are outside this suite.
"""
from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets/branch_authors"
CLI = ROOT / "scripts/add_branch_author.py"
REPORT = ROOT.parent / "branch-authors-contract"
ID = re.compile(r"[a-z0-9][a-z0-9-]{0,63}", re.ASCII)
AVATAR = re.compile(r"[a-z0-9][a-z0-9-]{0,63}\.webp", re.ASCII)


def snapshot(directory: Path) -> dict[str, str]:
    return {path.relative_to(directory).as_posix(): hashlib.sha256(path.read_bytes()).hexdigest()
            for path in sorted(directory.rglob("*")) if path.is_file()}


def unique_json(pairs):
    data = {}
    for key, value in pairs:
        if key in data:
            raise ValueError(f"Duplicate JSON key: {key}")
        data[key] = value
    return data


def read_manifest(directory: Path) -> dict:
    return json.loads((directory / "members.json").read_text(encoding="utf-8"), object_pairs_hook=unique_json)


def assert_manifest(test: unittest.TestCase, directory: Path) -> dict:
    """An independent oracle, deliberately not the CLI's own validation function."""
    data = read_manifest(directory)
    test.assertIsInstance(data, dict)
    test.assertIs(type(data.get("schemaVersion")), int)
    test.assertEqual(data["schemaVersion"], 1)
    test.assertIsInstance(data.get("members"), list)
    test.assertLessEqual(len(data["members"]), 499)
    ids, avatars = set(), set()
    for member in data["members"]:
        test.assertIsInstance(member, dict)
        test.assertTrue({"id", "nickname", "avatar"}.issubset(member))
        member_id, nickname, avatar = (member[key] for key in ("id", "nickname", "avatar"))
        test.assertIsInstance(member_id, str)
        test.assertRegex(member_id, ID)
        test.assertIsNotNone(ID.fullmatch(member_id))
        test.assertNotIn(member_id, ids)
        test.assertIsInstance(nickname, str)
        test.assertTrue(nickname.strip())
        test.assertLessEqual(len(nickname), 80)
        test.assertFalse(any(ord(char) < 32 or 127 <= ord(char) <= 159 for char in nickname))
        test.assertIsInstance(avatar, str)
        test.assertIsNotNone(AVATAR.fullmatch(avatar))
        test.assertNotIn(avatar, avatars)
        ids.add(member_id)
        avatars.add(avatar)
        image_path = directory / avatar
        test.assertTrue(image_path.is_file(), f"Missing referenced avatar: {avatar}")
        test.assertFalse(image_path.is_symlink())
        test.assertLessEqual(image_path.stat().st_size, 128 * 1024)
        with Image.open(image_path) as image:
            test.assertEqual(image.format, "WEBP")
            test.assertEqual(image.width, image.height)
            test.assertGreater(image.width, 0)
            test.assertLessEqual(image.width, 512)
            image.load()
            test.assertFalse(image.getexif())
    test.assertEqual(set(path.name for path in directory.glob("*.webp")), avatars,
                     "Asset tree contains an unreferenced avatar")
    test.assertFalse(list(directory.glob(".branch-author-*")), "Leaked staged asset")
    test.assertFalse((directory / ".members.lock").exists(), "Leaked CLI lock")
    return data


class BranchAuthorContract(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if not CLI.is_file() or not (ASSETS / "members.json").is_file():
            raise FileNotFoundError("Production CLI and manifest must exist before this suite")
        REPORT.mkdir(parents=True, exist_ok=True)

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix=self._testMethodName + "-", dir=REPORT)
        self.case = Path(self.temp.name)
        self.assets = self.case / "assets"
        shutil.copytree(ASSETS, self.assets)
        self.source = self.case / "source.png"
        Image.new("RGB", (96, 72), (70, 130, 210)).save(self.source)
        self.invocations = 0

    def tearDown(self):
        self.temp.cleanup()

    def run_cli(self, *extra: str, source: Path | None = None, nickname: str = "新成员",
                member_id: str | None = "new-author", assets: Path | None = None) -> tuple[int, str]:
        self.invocations += 1
        log = self.case / f"cli-{self.invocations}.log"
        command = [sys.executable, str(CLI), "--assets-dir", str(assets or self.assets),
                   "--avatar", str(source or self.source), "--nickname", nickname]
        if member_id is not None:
            command += ["--id", member_id]
        command += list(extra)
        env = dict(os.environ, PYTHONIOENCODING="utf-8", PYTHONDONTWRITEBYTECODE="1")
        with log.open("w", encoding="utf-8") as stream:
            process = subprocess.run(command, cwd=self.case, env=env, stdout=stream,
                                     stderr=subprocess.STDOUT, timeout=45)
        text = log.read_text(encoding="utf-8", errors="replace")
        persistent = REPORT / "cli-invocations.log"
        with persistent.open("a", encoding="utf-8") as stream:
            stream.write(f"{self.id()} invocation={self.invocations} exit={process.returncode}\n{text}\n")
        return process.returncode, text

    def assert_rejected_without_mutation(self, **kwargs):
        before = snapshot(self.assets)
        code, output = self.run_cli(**kwargs)
        self.assertNotEqual(code, 0, output)
        self.assertEqual(snapshot(self.assets), before, output)
        return output

    def write_manifest(self, value):
        (self.assets / "members.json").write_text(json.dumps(value, ensure_ascii=False) + "\n", encoding="utf-8")

    def test_production_assets_schema_identity_and_decodable_bounded_images(self):
        data = assert_manifest(self, ASSETS)
        identities = {member["id"]: member for member in data["members"]}
        self.assertIn("langlang", identities)
        self.assertIn("wu-shi-tian-kong", identities)
        self.assertEqual(identities["langlang"]["nickname"], "浪浪")
        self.assertEqual(identities["wu-shi-tian-kong"]["nickname"], "雾是天空想流泪")
        self.assertEqual(identities["langlang"]["avatar"], "langlang.webp")
        self.assertEqual(identities["wu-shi-tian-kong"]["avatar"], "wu-shi-tian-kong.webp")

    def test_explicit_add_preserves_existing_members_and_images(self):
        before = snapshot(self.assets)
        original = read_manifest(self.assets)
        code, output = self.run_cli(nickname="  测试🌫️成员  ")
        self.assertEqual(code, 0, output)
        payload = json.loads(output)
        self.assertFalse(payload["build"])
        self.assertFalse(payload["commit"])
        data = assert_manifest(self, self.assets)
        self.assertEqual(data["members"][:-1], original["members"])
        self.assertEqual(data["members"][-1], {"id": "new-author", "nickname": "  测试🌫️成员  ",
                                               "avatar": "new-author.webp"})
        after = snapshot(self.assets)
        for name, digest in before.items():
            if name != "members.json":
                self.assertEqual(after[name], digest)
        self.assertEqual(set(after) - set(before), {"new-author.webp"})

    def test_manifest_extension_fields_are_preserved_on_append(self):
        original = read_manifest(self.assets)
        original["extension"] = {"version": 5, "labels": ["甲", "乙"]}
        original["members"][0]["extra"] = {"keep": True}
        self.write_manifest(original)
        code, output = self.run_cli()
        self.assertEqual(code, 0, output)
        data = read_manifest(self.assets)
        self.assertEqual(data["extension"], original["extension"])
        self.assertEqual(data["members"][:-1], original["members"])
        self.assertEqual(len(data["members"]), len(original["members"]) + 1)

    def test_duplicate_explicit_id_rejected_and_tree_byte_identical(self):
        self.assert_rejected_without_mutation(member_id="langlang", nickname="覆盖尝试")

    def test_repeated_default_chinese_id_is_stable_and_nonduplicating(self):
        nickname = "新增成员甲"
        code, output = self.run_cli(nickname=nickname, member_id=None)
        self.assertEqual(code, 0, output)
        expected = "author-" + hashlib.sha256(nickname.encode("utf-8")).hexdigest()[:12]
        self.assertEqual(read_manifest(self.assets)["members"][-1]["id"], expected)
        self.assert_rejected_without_mutation(nickname=nickname, member_id=None)
        assert_manifest(self, self.assets)

    def test_repeated_default_ascii_id_is_stable_and_nonduplicating(self):
        code, output = self.run_cli(nickname="New Author 123", member_id=None)
        self.assertEqual(code, 0, output)
        self.assertEqual(read_manifest(self.assets)["members"][-1]["id"], "new-author-123")
        self.assert_rejected_without_mutation(nickname="New Author 123", member_id=None)

    def test_traversal_uppercase_reserved_and_oversized_ids_rejected(self):
        for member_id in ("../escape", "a/b", "a\\b", "/root", "A", "", "-x", "a.b", "a" * 65,
                          "con", "aux", "nul", "com1", "lpt9", "作者"):
            with self.subTest(member_id=member_id):
                self.assert_rejected_without_mutation(member_id=member_id)
        self.assertFalse((self.case / "escape.webp").exists())

    def test_blank_long_and_control_character_nicknames_rejected(self):
        for nickname in ("", "  \t", "x" * 81, "x\ny", "x\ty", "x\x7fy", "x\x85y"):
            with self.subTest(nickname=repr(nickname)):
                self.assert_rejected_without_mutation(nickname=nickname)

    def test_unrelated_existing_avatar_is_not_overwritten(self):
        (self.assets / "new-author.webp").write_bytes(b"reserved file content")
        self.assert_rejected_without_mutation()

    def test_existing_member_avatar_reference_is_preserved_even_if_image_missing(self):
        data = read_manifest(self.assets)
        data["members"][0]["avatar"] = "new-author.webp"
        self.write_manifest(data)
        self.assertFalse((self.assets / "new-author.webp").exists())
        self.assert_rejected_without_mutation()

    def test_nonstandard_json_numeric_constants_rejected(self):
        for constant in ("NaN", "Infinity", "-Infinity"):
            with self.subTest(constant=constant):
                content = '{"schemaVersion":1,"members":[],"extension":' + constant + '}'
                (self.assets / "members.json").write_text(content, encoding="utf-8")
                self.assert_rejected_without_mutation()

    def test_manifest_commit_failure_rolls_back_published_avatar_and_cleans_stages(self):
        # One explicit filesystem fault probe, separate from normal real CLI runs.
        # Only os.replace (the manifest commit point) fails; validators/encoder/append
        # execute unchanged, and the independent whole-tree snapshot is the oracle.
        before = snapshot(self.assets)
        code = r'''
import importlib.util
from pathlib import Path
import sys
from unittest.mock import patch
spec = importlib.util.spec_from_file_location("branch_author_cli_fault_probe", sys.argv[1])
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
with patch.object(module.os, "replace", side_effect=OSError("injected manifest commit failure")):
    try:
        module.append_author(Path(sys.argv[2]), Path(sys.argv[3]), "故障测试成员", "fault-author")
    except OSError:
        print("EXPECTED injected manifest commit failure")
    else:
        raise AssertionError("Expected manifest commit failure")
'''
        log = self.case / "filesystem-fault.log"
        env = dict(os.environ, PYTHONIOENCODING="utf-8", PYTHONDONTWRITEBYTECODE="1")
        with log.open("w", encoding="utf-8") as stream:
            result = subprocess.run([sys.executable, "-c", code, str(CLI), str(self.assets), str(self.source)],
                                    cwd=self.case, env=env, stdout=stream, stderr=subprocess.STDOUT, timeout=45)
        output = log.read_text(encoding="utf-8", errors="replace")
        self.assertEqual(result.returncode, 0, output)
        self.assertIn("EXPECTED injected manifest commit failure", output)
        self.assertEqual(snapshot(self.assets), before)

    def test_missing_and_nonimage_avatar_rejected(self):
        missing = self.case / "missing.png"
        self.assert_rejected_without_mutation(source=missing)
        corrupt = self.case / "corrupt.png"
        corrupt.write_bytes(b"not a valid image")
        self.assert_rejected_without_mutation(source=corrupt)
        corrupt.write_bytes(b"")
        self.assert_rejected_without_mutation(source=corrupt)

    def test_input_over_twenty_mib_rejected(self):
        large = self.case / "large.bin"
        with large.open("wb") as stream:
            stream.truncate(20 * 1024 * 1024 + 1)
        self.assert_rejected_without_mutation(source=large)

    def test_rectangular_image_is_center_cropped_and_bounded(self):
        image = Image.new("RGB", (1800, 600), "red")
        draw = ImageDraw.Draw(image)
        draw.rectangle((600, 0, 1199, 599), fill=(0, 220, 0))
        draw.rectangle((1200, 0, 1799, 599), fill="blue")
        image.save(self.source)
        code, output = self.run_cli()
        self.assertEqual(code, 0, output)
        assert_manifest(self, self.assets)
        with Image.open(self.assets / "new-author.webp") as result:
            self.assertEqual(result.size, (512, 512))
            for point in ((8, 256), (256, 256), (504, 256)):
                red, green, blue = result.convert("RGB").getpixel(point)
                self.assertGreater(green, red + 100)
                self.assertGreater(green, blue + 100)

    def test_small_image_is_not_upscaled_and_alpha_is_preserved(self):
        Image.new("RGBA", (32, 18), (30, 60, 200, 70)).save(self.source)
        code, output = self.run_cli()
        self.assertEqual(code, 0, output)
        with Image.open(self.assets / "new-author.webp") as result:
            self.assertEqual(result.size, (18, 18))
            self.assertIn("A", result.getbands())
            self.assertAlmostEqual(result.getpixel((9, 9))[3], 70, delta=2)

    def test_exif_orientation_precedes_crop_and_source_metadata_is_removed(self):
        source = self.case / "oriented.jpg"
        image = Image.new("RGB", (120, 60), (220, 10, 10))
        ImageDraw.Draw(image).rectangle((60, 0, 119, 59), fill=(10, 10, 220))
        exif = Image.Exif()
        exif[274] = 6  # Clockwise 90 degrees: source left/right becomes top/bottom.
        exif[315] = "private source author"
        image.save(source, quality=95, exif=exif)
        code, output = self.run_cli(source=source)
        self.assertEqual(code, 0, output)
        with Image.open(self.assets / "new-author.webp") as result:
            self.assertEqual(result.size, (60, 60))
            self.assertFalse(result.getexif())
            self.assertFalse(result.info.get("exif"))
            rgb = result.convert("RGB")
            top, bottom = rgb.getpixel((30, 5)), rgb.getpixel((30, 55))
            self.assertGreater(top[0], top[2] + 100)
            self.assertGreater(bottom[2], bottom[0] + 100)

    def test_more_than_twenty_four_megapixels_rejected(self):
        source = self.case / "pixels.png"
        Image.new("RGB", (5001, 4800), "white").save(source, compress_level=1)
        self.assertLess(source.stat().st_size, 20 * 1024 * 1024)
        self.assert_rejected_without_mutation(source=source)

    def test_animated_image_uses_first_frame(self):
        source = self.case / "animated.gif"
        first = Image.new("RGB", (48, 48), (220, 20, 20))
        first.save(source, save_all=True, append_images=[Image.new("RGB", (48, 48), "blue")],
                   duration=50, loop=0)
        code, output = self.run_cli(source=source)
        self.assertEqual(code, 0, output)
        with Image.open(self.assets / "new-author.webp") as result:
            red, green, blue = result.convert("RGB").getpixel((24, 24))
            self.assertGreater(red, blue + 100)
            self.assertGreater(red, green + 100)

    def test_bad_schema_and_root_types_rejected_without_mutation(self):
        for value in ([], None, {}, {"schemaVersion": True, "members": []},
                      {"schemaVersion": 2, "members": []}, {"schemaVersion": 1, "members": {}},
                      {"schemaVersion": 1, "members": [None]}):
            with self.subTest(value=value):
                self.write_manifest(value)
                self.assert_rejected_without_mutation()

    def test_invalid_json_duplicate_keys_and_non_utf8_rejected(self):
        for content in (b"{", b' {"schemaVersion":1,"schemaVersion":1,"members":[]} ', b"\xff\xfe"):
            with self.subTest(content=content):
                (self.assets / "members.json").write_bytes(content)
                self.assert_rejected_without_mutation()

    def test_existing_duplicate_id_or_avatar_rejected(self):
        original = read_manifest(self.assets)
        for key in ("id", "avatar"):
            with self.subTest(key=key):
                value = json.loads(json.dumps(original))
                value["members"][1][key] = value["members"][0][key]
                self.write_manifest(value)
                self.assert_rejected_without_mutation()

    def test_existing_malformed_member_fields_rejected(self):
        original = read_manifest(self.assets)
        mutations = (("id", "../escape"), ("nickname", ""), ("nickname", 123),
                     ("avatar", "../escape.webp"), ("avatar", "https://host/avatar.webp"))
        for key, content in mutations:
            with self.subTest(key=key, content=content):
                value = json.loads(json.dumps(original))
                value["members"][0][key] = content
                self.write_manifest(value)
                self.assert_rejected_without_mutation()

    def test_busy_lock_is_preserved_and_no_partial_asset_is_written(self):
        lock = self.assets / ".members.lock"
        lock.write_text("another active writer", encoding="utf-8")
        self.assert_rejected_without_mutation()
        self.assertEqual(lock.read_text(encoding="utf-8"), "another active writer")

    def test_missing_manifest_or_assets_directory_rejected(self):
        (self.assets / "members.json").unlink()
        self.assert_rejected_without_mutation()
        missing = self.case / "missing-assets"
        code, output = self.run_cli(assets=missing)
        self.assertNotEqual(code, 0, output)
        self.assertFalse(missing.exists())

    def capacity_fixture(self, count: int) -> Path:
        directory = self.case / f"capacity-{count}"
        directory.mkdir()
        image = io.BytesIO()
        Image.new("RGB", (8, 8), (120, 90, 180)).save(image, format="WEBP")
        encoded = image.getvalue()
        members = [{"id": f"fixture-{index}", "nickname": f"成员{index}", "avatar": f"fixture-{index}.webp"}
                   for index in range(count)]
        for member in members:
            (directory / member["avatar"]).write_bytes(encoded)
        (directory / "members.json").write_text(
            json.dumps({"schemaVersion": 1, "members": members}, ensure_ascii=False), encoding="utf-8")
        return directory

    def test_capacity_four_hundred_ninety_eight_to_ninety_nine_succeeds(self):
        self.assets = self.capacity_fixture(498)
        before = read_manifest(self.assets)
        code, output = self.run_cli(member_id="author-499")
        self.assertEqual(code, 0, output)
        after = assert_manifest(self, self.assets)
        self.assertEqual(len(after["members"]), 499)
        self.assertEqual(after["members"][:-1], before["members"])

    def test_capacity_four_hundred_ninety_nine_rejects_five_hundredth(self):
        self.assets = self.capacity_fixture(499)
        self.assert_rejected_without_mutation(member_id="author-500")
        self.assertEqual(len(read_manifest(self.assets)["members"]), 499)

    def test_existing_five_hundred_member_manifest_is_rejected(self):
        self.assets = self.capacity_fixture(500)
        self.assert_rejected_without_mutation(member_id="author-501")
        self.assertEqual(len(read_manifest(self.assets)["members"]), 500)

    def test_two_writers_with_same_id_publish_exactly_one_member(self):
        command = [sys.executable, str(CLI), "--assets-dir", str(self.assets), "--avatar", str(self.source),
                   "--nickname", "并发单成员", "--id", "race-author"]
        env = dict(os.environ, PYTHONIOENCODING="utf-8", PYTHONDONTWRITEBYTECODE="1")
        logs = [self.case / f"writer-{index}.log" for index in range(2)]
        with logs[0].open("w", encoding="utf-8") as first, logs[1].open("w", encoding="utf-8") as second:
            processes = [subprocess.Popen(command, cwd=self.case, env=env, stdout=stream,
                                          stderr=subprocess.STDOUT) for stream in (first, second)]
            try:
                codes = [process.wait(timeout=45) for process in processes]
            finally:
                for process in processes:
                    if process.poll() is None:
                        process.kill()
                        process.wait(timeout=10)
        self.assertEqual(sum(code == 0 for code in codes), 1,
                         "\n".join(path.read_text(encoding="utf-8") for path in logs))
        data = assert_manifest(self, self.assets)
        self.assertEqual(sum(member["id"] == "race-author" for member in data["members"]), 1)


class RecordingResult(unittest.TextTestResult):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self.passed = []

    def addSuccess(self, test):
        self.passed.append(test.id())
        super().addSuccess(test)


def main() -> int:
    global REPORT
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--report-dir", type=Path, default=REPORT)
    parser.add_argument("-v", "--verbose", action="store_true")
    args = parser.parse_args()
    REPORT = args.report_dir.resolve()
    # Enforce read-only production even if the caller accidentally supplies its path.
    if REPORT == ROOT or ROOT in REPORT.parents:
        parser.error("--report-dir must be outside the repository")
    REPORT.mkdir(parents=True, exist_ok=True)
    production = {str(CLI.relative_to(ROOT)): hashlib.sha256(CLI.read_bytes()).hexdigest(),
                  **{"assets/" + name: digest for name, digest in snapshot(ASSETS).items()}}
    log = io.StringIO()
    runner = unittest.TextTestRunner(stream=log, verbosity=2 if args.verbose else 1, resultclass=RecordingResult)
    result = runner.run(unittest.defaultTestLoader.loadTestsFromTestCase(BranchAuthorContract))
    output = log.getvalue()
    (REPORT / "unittest.log").write_text(output, encoding="utf-8")
    print(output, end="", flush=True)
    after = {str(CLI.relative_to(ROOT)): hashlib.sha256(CLI.read_bytes()).hexdigest(),
             **{"assets/" + name: digest for name, digest in snapshot(ASSETS).items()}}
    unchanged = production == after
    code = 0 if result.wasSuccessful() and unchanged else 1
    summary = {"exit_code": code, "tests_run": result.testsRun, "passed": result.passed,
               "failures": [{"test": str(test), "traceback": trace} for test, trace in result.failures],
               "errors": [{"test": str(test), "traceback": trace} for test, trace in result.errors],
               "production_sha256_before": production, "production_sha256_after": after,
               "production_unchanged": unchanged, "fixtures_outside_repo": True,
               "real_cli_subprocesses": True, "mocked_cli": False,
               "explicit_filesystem_fault_probe": "os.replace raises at manifest commit; whole-tree rollback verified",
               "device_tested": False,
               "canvas_render_tested": False, "gradle_invoked": False, "network_downloads": False}
    (REPORT / "result.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if not unchanged:
        print("Production inputs changed during tests; rerun after collaborator edits settle", file=sys.stderr)
    print(f"Evidence: {REPORT / 'result.json'}", flush=True)
    return code


if __name__ == "__main__":
    raise SystemExit(main())

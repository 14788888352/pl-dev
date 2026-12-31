#!/usr/bin/env python3
"""WeKit 1970 panel fidelity/resources + actual K2/Compose Android SDK compilation.

No Gradle, APK or device is used. Default mode requires prepared pinned dependencies
and compiles every production original/**/*.kt, including state, models, image IO,
Coil and the complete seven-file M3 widget closure. Only external host services are
replaced by the reviewed fixture boundaries. --static-only is deliberately labelled
as a source/resource check, never as a successful compiler run.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from zipfile import ZipFile

import prepare_wekit_panel_regression_deps as dependencies


ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT.parent / ".toolchain"
MAIN = ROOT / "app/src/main/java/t/mma"
PANEL = MAIN / "hooks/items/homesidepanel"
ORIGINAL = PANEL / "original"
FIXTURES = ROOT / "scripts/fixtures/wekit_panel_original"
MANIFEST = FIXTURES / "sources.json"
UPSTREAM = "e09e52aabbfbf8370c1b149371821c76258c6c5d"
HOME_IMAGE_OWNER = "            imageLoader = GlobalImageLoader,\n"
HOME_AVATAR_CROP = "            contentScale = ContentScale.Crop,\n            alignment = Alignment.Center,\n"
HOME_AVATAR_FRAME = "    HomeSidePanelAvatarFrame(size) {\n"
HOME_AVATAR_END = "    }\n    }\n}\n\n@Composable\nprivate fun HomeSidePanelToolbarStatus("
PANEL_AVATAR_SETTINGS = "        HomeSidePanelAvatarSettings()\n"
RESOURCE = re.compile(r"(?<![\w.])(?:t\.mma\.)?R\.(\w+)\.(\w+)")
KOTLIN_NAME = r"(?:[A-Za-z_]\w*|`[^`\r\n]+`)"
KOTLIN_PATH = KOTLIN_NAME + r"(?:\." + KOTLIN_NAME + r")*"
HEADER_DECLARATION = re.compile(r"(?:package " + KOTLIN_PATH + r"|import " + KOTLIN_PATH +
                                r"(?:\.\*)?(?: as " + KOTLIN_NAME + r")?)")
EXPECTED_UI = {
    "HomeSidePanelContent.kt", "HomeSidePanelHome.kt", "HomeSidePanelActionCards.kt",
    "HomeSidePanelAddPages.kt", "HomeSidePanelCardFrame.kt", "HomeSidePanelCardSettings.kt",
    "HomeSidePanelDataCards.kt", "HomeSidePanelDragUi.kt", "HomeSidePanelImageCard.kt",
    "HomeSidePanelPreview.kt", "ui/BaseItemContainer.kt", "ui/BaseWidget.kt", "ui/SegmentedColumn.kt",
    "ui/SwitchWidget.kt", "ui/NumberPickerWidget.kt", "ui/DropDownMenuWidget.kt", "ui/M3Shape.kt",
}


def check(condition: bool, message: str) -> None:
    if not condition:
        raise AssertionError(message)


def normalized(source: str) -> str:
    # Preserve every body character, comment, literal and blank line. Only normalize
    # platform line endings and omit complete declarations in the file HEADER only.
    # Never drop an import-looking line inside a Kotlin raw string/comment/body, or
    # a semicolon-separated declaration plus executable code on an import line.
    result = []
    header, block_comment = True, False
    for line in source.replace("\r\n", "\n").splitlines(keepends=True):
        text = line.removesuffix("\n")
        stripped = text.lstrip()
        if header and not block_comment and HEADER_DECLARATION.fullmatch(text):
            continue
        result.append(line)
        if not header:
            continue
        if block_comment:
            if "*/" in text:
                block_comment = False
        elif stripped.startswith("/*"):
            block_comment = "*/" not in stripped[2:]
        elif stripped and not stripped.startswith("//"):
            header = False
    return "".join(result)


def normalized_target(relative: str, source: str) -> str:
    if relative == "HomeSidePanelHome.kt":
        check(source.count(HOME_IMAGE_OWNER) == 1,
              "Home avatar must have exactly one explicit module-owned ImageLoader")
        check("model = profile.avatarUrl,\n" + HOME_IMAGE_OWNER in source,
               "The only permitted Home body change belongs to the avatar AsyncImage")
        source = source.replace(HOME_IMAGE_OWNER, "", 1)
        check(source.count(HOME_AVATAR_CROP) == 1 and source.count(HOME_AVATAR_FRAME) == 1,
              "Avatar crop and local effect frame must each occur once")
        check(source.count(HOME_AVATAR_END) == 1, "Avatar frame must close before ToolbarStatus")
        source = source.replace(HOME_AVATAR_CROP, "", 1).replace(HOME_AVATAR_FRAME, "", 1)
        source = source.replace(HOME_AVATAR_END,
                                "    }\n}\n\n@Composable\nprivate fun HomeSidePanelToolbarStatus(", 1)
    elif relative == "HomeSidePanelCardSettings.kt":
        check(source.count(PANEL_AVATAR_SETTINGS) == 1, "Avatar settings must be appended once")
        section_start = source.index("fun HomeSidePanelPanelSettings(")
        section_end = source.index("fun HomeSidePanelDateTimeSettings(", section_start)
        section = source[section_start:section_end]
        scroll = "            .fillMaxSize()\n            .verticalScroll(rememberScrollState())\n"
        check(section.count(scroll) == 1 and PANEL_AVATAR_SETTINGS in section,
              "Only the existing panel gear page may add scrolling/avatar controls")
        section = section.replace(scroll, "            .fillMaxSize()\n", 1).replace(PANEL_AVATAR_SETTINGS, "", 1)
        source = source[:section_start] + section + source[section_end:]
    return normalized(source)


def fidelity(reference: Path | None) -> dict:
    manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    check(manifest["upstream"] == UPSTREAM and manifest["schema"] == 1, "Unreviewed fidelity baseline")
    check(len(manifest["files"]) == 17 and {record["target"] for record in manifest["files"]} == EXPECTED_UI,
          "Fidelity must cover every distinct original UI and M3 file, without substitutes")
    for record in manifest["files"]:
        relative = record["target"]
        path = ORIGINAL / relative
        source = path.read_text(encoding="utf-8")
        check("\ufeff" not in source, "BOM in original UI: " + relative)
        check("dev.ujhhgtg.wekit" not in source, "Unmigrated namespace in original UI: " + relative)
        body = normalized_target(relative, source)
        actual = hashlib.sha256(body.encode("utf-8")).hexdigest()
        check(actual == record["normalized_sha256"], "Original layout/body drift: " + relative)
        if reference:
            original = reference / record["source"]
            raw = original.read_bytes()
            check(hashlib.sha256(raw).hexdigest() == record["source_sha256"],
                  "Reference archive has changed: " + record["source"])
            check(normalized(raw.decode("utf-8")) == body, "Reference body differs: " + relative)
    # Negative controls prove that body drift cannot hide in ignored header syntax.
    sample = (ORIGINAL / "HomeSidePanelHome.kt").read_text(encoding="utf-8")
    baseline = normalized_target("HomeSidePanelHome.kt", sample)
    check(normalized_target("HomeSidePanelHome.kt", sample + "\n// unexpected layout change\n") != baseline,
           "Fidelity negative control failed")
    check(normalized('package old.name\nimport old.Name\nval value = """\nimport body.text\n"""\n') ==
          'val value = """\nimport body.text\n"""\n', "Raw-string normalization negative control failed")
    check(normalized('import changed.Name; val injected = 1\n') == 'import changed.Name; val injected = 1\n',
          "Executable import-line normalization negative control failed")
    check(normalized('/*\nimport comment.text\n*/\nimport old.Name\nval n = 1\n') ==
          '/*\nimport comment.text\n*/\nval n = 1\n', "Comment normalization negative control failed")
    image = (ORIGINAL / "HomeSidePanelImageCard.kt").read_text(encoding="utf-8")
    changed = image.replace("imageLoader = GlobalImageLoader,", "imageLoader = changedLoader,")
    check(changed != image and normalized(changed) != normalized(image),
          "Image-card loader must remain part of its exact original body hash")
    for old, new in (("contentScale = ContentScale.Crop", "contentScale = ContentScale.Fit"),
                     ("alignment = Alignment.Center", "alignment = Alignment.TopStart"),
                     ("HomeSidePanelAvatarFrame(size)", "HomeSidePanelAvatarFrame(32.dp)")):
        changed = sample.replace(old, new, 1)
        check(changed != sample, "Missing avatar fidelity mutation: " + old)
        try:
            normalized_target("HomeSidePanelHome.kt", changed)
        except AssertionError:
            pass
        else:
            raise AssertionError("Unexpected avatar bridge mutation accepted: " + old)
    print("PASS original 17-file UI/M3 normalized SHA-256 fidelity (exact body; reviewed avatar crop/frame/settings bridges)", flush=True)
    return manifest


def production_sources() -> list[Path]:
    files = sorted(ORIGINAL.rglob("*.kt"))
    check(len(files) >= 39, "Incomplete original panel production source closure")
    required = ("HomeSidePanelState.kt", "HomeSidePanelLayout.kt", "HomeSidePanelEditor.kt",
                "HomeSidePanelRuntime.kt", "HomeSidePanelWeather.kt", "HomeSidePanelHitokoto.kt",
                "HomeSidePanelImageAssets.kt", "HomeSidePanelHostBridge.kt", "OriginalHomeSidePanelSession.kt")
    for name in required:
        check(ORIGINAL / name in files, "Missing real production source: " + name)
    # Compile real compatibility models and theme consumer, rather than faking their
    # data structures, serialization, ColorScheme, or MaterialKolor APIs.
    files.extend(MAIN / relative for relative in (
        "hooks/items/homesidepanel/HomeSidePanelContentSession.kt",
        "hooks/items/homesidepanel/HomeSidePanelSettings.kt",
        "hooks/items/homesidepanel/HomeSidePanelPageLauncher.kt",
        "hooks/items/homesidepanel/panel/PanelLayout.kt",
        "hooks/items/homesidepanel/panel/data/HomeSidePanelDataModels.kt",
        "hooks/items/homeextension/HomeWeather.kt",
        "hooks/core/IdleSerialExecutor.kt",
        "hooks/api/model/WeChatContact.kt",
        "hooks/items/monetengine/MonetEngineSettings.kt",
        "hooks/items/monetengine/engine/MonetModels.kt",
        "hooks/items/homesidepanel/HomeSidePanelFeature.kt",
        "hooks/items/homesidepanel/HomeSidePanelRuntime.kt",
        "hooks/items/homesidepanel/HomeSidePanelDrawer.kt",
        "hooks/items/homesidepanel/HomeSidePanelHost.kt",
        "hooks/items/homesidepanel/HomeSidePanelHostProfile.kt",
        "hooks/items/homesidepanel/SidePanelEdgeGesture.kt",
        "hooks/items/homesidepanel/AvatarHeaderEffect.kt",
        "hooks/items/homesidepanel/AvatarEffectOptions.kt",
        "hooks/items/homesidepanel/HomeAvatarPreferences.kt",
        "hooks/items/homesidepanel/HomeAvatarHeaderGeometry.kt",
        "hooks/items/homesidepanel/GradientOrbitStroke.kt",
        "hooks/core/FeatureResourceScope.kt",
        "hooks/core/HookRegistry.kt",
        "hooks/core/DexInstallScheduler.kt",
        "utils/KavaReflector.kt",
        "resources/ModuleResourceContext.kt",
        "ui/FeatureSettingsProvider.kt",
        "ui/SimpleFeatureSettingsProvider.kt",
        "ui/miuix/SettingsComposeContext.kt",
    ))
    files.append(ROOT / "app/src/modern/java/de/robv/android/xposed/XC_MethodHook.java")
    check(all(path.is_file() for path in files), "Missing actual compatibility source")
    return files


def resource_tables() -> dict[str, dict[tuple[str, str], ET.Element]]:
    tables = {}
    res = ROOT / "app/src/main/res"
    for locale in ("values", "values-zh-rCN", "values-zh-rTW"):
        entries = {}
        for path in sorted((res / locale).glob("*.xml")):
            root = ET.parse(path).getroot()
            for element in root:
                name = element.get("name")
                if not name:
                    continue
                kind = element.get("type") if element.tag == "item" else element.tag
                if kind in ("string-array", "integer-array"):
                    kind = "array"
                key = (kind, name)
                check(key not in entries, f"Duplicate resource {locale}: {key} in {path.name}")
                entries[key] = element
        # File resources are real names as well; this supports new toolbar assets.
        for folder in res.iterdir():
            if folder.is_dir() and not folder.name.startswith("values"):
                kind = folder.name.split("-", 1)[0]
                for path in folder.iterdir():
                    if path.is_file():
                        entries.setdefault((kind, path.name.split(".", 1)[0]), ET.Element(kind))
        tables[locale] = entries
    return tables


def resource_digest(element: ET.Element) -> str:
    """Canonical XML content, including styled text, attributes and Android escapes.

    XML entities are decoded by the XML parser and attributes are sorted. Only
    array-container indentation is discarded; every string/item/markup character
    (including leading/trailing spaces and literal backslash escapes) is retained.
    """
    def node(value: ET.Element, array_container: bool = False) -> list:
        text = value.text or ""
        if array_container and not text.strip():
            text = ""
        children = []
        for child in value:
            tail = child.tail or ""
            if array_container and not tail.strip():
                tail = ""
            children.append([node(child), tail])
        return [value.tag, sorted(value.attrib.items()), text, children]

    content = node(element, element.tag in ("string-array", "integer-array", "array"))
    encoded = json.dumps(content, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    return hashlib.sha256(encoded).hexdigest()


def resource_ids(sources: list[Path], manifest: dict, reference: Path | None = None) -> set[tuple[str, str]]:
    references = set()
    for source in sources:
        # Android framework IDs belong to android.jar, not the generated module R.
        body = source.read_text(encoding="utf-8").replace("android.R.", "frameworkR.")
        references.update(RESOURCE.findall(body))
    tables = resource_tables()
    expected = {("string", name) for name in manifest["resource_strings"]}
    arrays = {("array", name): size for name, size in manifest["resource_arrays"].items()}
    # Three original host-driver labels may no longer be code references after
    # the host bridge replaces that driver; their definitions still stay covered.
    check(len(expected) == 188 and arrays == {("array", "home_side_panel_lunar_day_names"): 30,
                                              ("array", "home_side_panel_lunar_month_names"): 12},
          "Incomplete original 190-resource baseline")
    for locale, table in tables.items():
        missing = (expected | set(arrays) | {ref for ref in references if ref[0] in ("string", "array")}) - set(table)
        check(not missing, f"Unresolved original localized resources in {locale}: {sorted(missing)}")
        for key, size in arrays.items():
            check(len(table[key].findall("item")) == size, f"Incomplete lunar array in {locale}: {key}")
        baseline = manifest["localized_resources"][locale]
        check(set(baseline["entries"]) == {kind + ":" + name for kind, name in expected | set(arrays)},
              f"Incomplete literal resource fidelity manifest: {locale}")
        for key, digest in baseline["entries"].items():
            kind, name = key.split(":", 1)
            check(resource_digest(table[(kind, name)]) == digest,
                  f"Original resource literal/markup/escape drift: {locale}/{key}")
        if reference:
            original_xml = reference.parents[3] / "res" / baseline["source"]
            raw = original_xml.read_bytes()
            check(hashlib.sha256(raw).hexdigest() == baseline["source_sha256"],
                  "Reference resource archive has changed: " + baseline["source"])
            original_entries = {(("array" if element.tag.endswith("-array") else element.tag), element.get("name")): element
                                for element in ET.fromstring(raw)}
            for key, digest in baseline["entries"].items():
                kind, name = key.split(":", 1)
                check(resource_digest(original_entries[(kind, name)]) == digest,
                      f"Reference resource literal differs: {locale}/{key}")
    missing = references - set(tables["values"])
    check(not missing, "Unresolved real module resource IDs: " + str(sorted(missing)))
    # All language variants must retain the same printf argument types/indexes.
    pattern = re.compile(r"%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z%]")
    for key in expected:
        signatures = []
        for table in tables.values():
            text = "".join(table[key].itertext())
            signatures.append(sorted(token for token in pattern.findall(text) if token != "%%"))
        check(signatures.count(signatures[0]) == len(signatures), "Translated format arguments differ: " + str(key))
    print(f"PASS real resource IDs + exact localized XML content hashes: {len(references)} IDs; "
          f"{len(expected)} strings + {len(arrays)} arrays x 3 locales", flush=True)
    return references


def write_resource_class(work: Path, references: set[tuple[str, str]]) -> Path:
    # IDs are derived only after resolving actual resource definitions above.
    groups = {}
    for kind, name in sorted(references):
        groups.setdefault(kind, []).append(name)
    lines = ["package t.mma", "object R {"]
    number = 0x7F010000
    for kind, names in sorted(groups.items()):
        lines.append(f"    object {kind} {{")
        for name in names:
            number += 1
            lines.append(f"        const val {name}: Int = {number}")
        lines.append("    }")
    lines.append("}")
    result = work / "R.kt"
    result.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return result


def classpath_file(output: Path, record: dict) -> Path:
    path = output / record["filename"]
    return path.with_suffix(".jar") if path.suffix == ".aar" else path


def java_executable() -> str:
    configured = os.environ.get("JAVA")
    if configured:
        return configured
    home = os.environ.get("JAVA_HOME")
    if home:
        return str(Path(home) / "bin" / ("java.exe" if os.name == "nt" else "java"))
    java = shutil.which("java")
    fallback = TOOLS / "jdk-21.0.13+9/bin/java.exe"
    if java:
        return java
    if fallback.is_file():
        return str(fallback)
    raise RuntimeError("Set JAVA_HOME to a JDK 21 installation")


def quoted_argument(value: object) -> str:
    # Kotlin's @argfile reader accepts Java-style quoting. Forward slashes avoid
    # Windows backslash escape ambiguity and work on both supported CI platforms.
    return '"' + str(value).replace("\\", "/").replace('"', '\\"') + '"'


def check_android_metadata(output: Path, sdk: Path, records: list[dict]) -> dict:
    metadata = dependencies.aar_requirements(output, records)
    sdk_properties = dependencies.properties(sdk.with_name("source.properties").read_text(encoding="utf-8"))
    check(sdk_properties.get("Pkg.Desc", "").startswith("Android SDK Platform"),
          "Expected genuine Android SDK Platform source.properties beside android.jar")
    level = sdk_properties["AndroidVersion.ApiLevel"].split(".")
    api = int(level[0])
    minor = int(sdk_properties.get("AndroidVersion.ApiMinor", level[1] if len(level) > 1 else "0"))
    extension = int(sdk_properties.get("AndroidVersion.ExtensionLevel", "0"))
    build = (ROOT / "build.gradle.kts").read_text(encoding="utf-8")
    version = re.search(r'id\("com\.android\.application"\)\s+version\s+"([^"]+)"', build)
    check(version is not None, "Missing actual project AGP version")
    dependencies.validate_requirements(metadata, api, version[1], minor, extension)
    metadata.update(actual_compile_sdk=api, actual_agp=version[1])
    print(f"PASS real AAR metadata: {metadata['metadata_archives']} archives; "
          f"minCompileSdk={metadata['min_compile_sdk']} minAGP={metadata['min_agp']}; "
          f"actual SDK={api} AGP={version[1]}", flush=True)
    return metadata


def compile_sdk(output: Path, sdk: Path, sources: list[Path], references: set[tuple[str, str]],
                work: Path) -> tuple[Path, list[Path]]:
    records = dependencies.verify(output)
    metadata = check_android_metadata(output, sdk, records)
    (work / "android-metadata.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
    with ZipFile(sdk) as archive:
        archive.getinfo("android/os/Build$VERSION_CODES_FULL.class")  # real API 36+, no Android stubs
    runtime = [classpath_file(output, record) for record in records if record["role"] != "plugin"]
    classpath = [sdk, *(classpath_file(output, record) for record in records if record["role"] == "classpath")]
    plugin = [output / record["filename"] for record in records if record["role"] == "plugin"]
    fixtures = sorted((FIXTURES / "host").glob("*"))
    check(fixtures and all(p.suffix in (".kt", ".java") for p in fixtures), "Missing host boundary fixtures")
    for path in fixtures:
        body = path.read_text(encoding="utf-8")
        check("package t.mma.hooks.items.homesidepanel.original" not in body,
              "A fixture must never replace original UI/state/models: " + path.name)
        check(not re.search(r"package (?:android\b|androidx\b|coil3\b|com\.composables\b|kotlinx\b)", body),
              "A fixture must never replace Android, Compose, Coil, icons or serialization: " + path.name)
    classes = work / "classes"
    args = ["-no-stdlib", "-no-reflect", "-jvm-target", "17", "-module-name", "wekit_panel_original_regression",
            *(f"-Xplugin={path}" for path in plugin), "-classpath", os.pathsep.join(map(str, classpath)),
            "-d", classes, *sources, *fixtures, write_resource_class(work, references)]
    argument_file = work / "compiler.args"
    argument_file.write_text("\n".join(map(quoted_argument, args)) + "\n", encoding="utf-8")
    command = [java_executable(), "-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8",
               "-Xmx1536m", "-cp", os.pathsep.join(map(str, runtime)),
               "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(argument_file)]
    print(f"RUN actual K2 2.4.0 + Compose/serialization plugins: {len(sources)} production sources; SDK {sdk}", flush=True)
    result = subprocess.run(command, cwd=ROOT, timeout=240, text=True, encoding="utf-8", errors="replace",
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    (work / "compiler.log").write_text(result.stdout, encoding="utf-8")
    print(result.stdout, end="", flush=True)
    check(result.returncode == 0, f"Actual SDK compilation failed (exit {result.returncode}); see {work / 'compiler.log'}")
    required = (
        "HomeSidePanelContentKt.class", "HomeSidePanelHomeKt.class", "HomeSidePanelState.class",
        "HomeSidePanelLayout$$serializer.class", "HomeSidePanelRuntimeStore.class",
        "HomeSidePanelImageAssetStore.class", "OriginalHomeSidePanelSession.class",
        "HomeSidePanelWeather.class", "HomeSidePanelHitokoto.class", "HomeSidePanelHostBridge.class",
        "ui/BaseWidgetKt.class", "ui/DropDownMenuWidgetKt.class", "ui/NumberPickerWidgetKt.class",
        "OriginalHomeSidePanelToolbar.class", "HomeSidePanelNative8080.class",
    )
    package = classes / "t/mma/hooks/items/homesidepanel/original"
    for name in required:
        check((package / name).is_file(), "Missing emitted production/serialization class: " + name)
    for name in ("HomeSidePanelFeature", "HomeSidePanelRuntime", "HomeSidePanelDrawer", "HomeSidePanelHost", "SidePanelEdgeGesture"):
        check((classes / "t/mma/hooks/items/homesidepanel" / (name + ".class")).is_file(),
              "Missing real integration class: " + name)
    java = Path(java_executable())
    javac = str(java.with_name("javac.exe" if os.name == "nt" else "javac"))
    java_sources = [p for p in [*sources, *fixtures] if p.suffix == ".java"]
    java_args = work / "javac.args"
    java_args.write_text("\n".join(map(quoted_argument, ["--release", "17", "-encoding", "UTF-8",
                         "-classpath", os.pathsep.join(map(str, [classes, *classpath])),
                         "-d", classes, *java_sources])) + "\n", encoding="utf-8")
    compiled_java = subprocess.run([javac, "@" + str(java_args)], cwd=ROOT, timeout=90,
                                  text=True, encoding="utf-8", errors="replace", stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    (work / "javac.log").write_text(compiled_java.stdout, encoding="utf-8")
    print(compiled_java.stdout, end="", flush=True)
    check(compiled_java.returncode == 0, "Host API Java boundary compilation failed")
    print(f"PASS actual Android SDK compile: {len(sources)} production sources; real UI/M3/icons/Coil/models + Feature/Runtime/Drawer/Host/editor routing/native", flush=True)
    return classes, classpath


def run_models(output: Path, classes: Path, classpath: list[Path], work: Path) -> None:
    harness = ROOT / "scripts/wekit_panel_models_test.kt"
    check(harness.is_file(), "Missing standalone production model regression harness")
    records = dependencies.verify(output)
    runtime = [classpath_file(output, record) for record in records if record["role"] != "plugin"]
    tests = work / "model-tests"
    arguments = work / "model-compiler.args"
    arguments.write_text("\n".join(map(quoted_argument, ["-no-stdlib", "-no-reflect", "-jvm-target", "17",
                         "-module-name", "wekit_panel_model_tests", f"-Xfriend-paths={classes}",
                         "-classpath", os.pathsep.join(map(str, [classes, *classpath])), "-d", tests, harness])) + "\n",
                         encoding="utf-8")
    result = subprocess.run([java_executable(), "-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8",
                             "-Xmx768m", "-cp", os.pathsep.join(map(str, runtime)),
                             "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "@" + str(arguments)],
                            cwd=ROOT, timeout=150, text=True, encoding="utf-8", errors="replace",
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    (work / "model-compiler.log").write_text(result.stdout, encoding="utf-8")
    print(result.stdout, end="", flush=True)
    check(result.returncode == 0, "Actual production-model harness compilation failed")
    result = subprocess.run([java_executable(), "-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8",
                             "-cp", os.pathsep.join(map(str, [tests, classes, *classpath])),
                             "t.mma.hooks.items.homesidepanel.original.WekitPanelModelsTest"],
                            cwd=ROOT, timeout=150, text=True, encoding="utf-8", errors="replace",
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    (work / "model-tests.log").write_text(result.stdout, encoding="utf-8")
    print(result.stdout, end="", flush=True)
    check(result.returncode == 0, "Actual production-model JVM regression failed")
    check("WEKIT_PANEL_MODELS_TESTS total=67 passed=67 failed=0 original=63 lifecycle=4" in result.stdout,
          "Production-model harness did not report all 63 original + 4 lifecycle cases")


def run_behavior_suites(output: Path, sdk: Path, classes: Path, work: Path) -> dict[str, int]:
    """Reuse real production bytecode; dedicated suites only overlay host boundaries.

    These scripts import compiler helpers from this module, not main(), so this is
    intentionally one SDK closure followed by independent executable assertions.
    """
    (work / "behavior-temp").mkdir(parents=True, exist_ok=True)
    environment = os.environ.copy()
    environment.update(WEKIT_PANEL_TEST_DEPS=str(output), WEKIT_PANEL_ANDROID_JAR=str(sdk),
                       ANDROID_JAR=str(sdk), PYTHONUTF8="1",
                       JAVA=java_executable(), HCHAT_TEST_TMP=str(work / "behavior-temp"))
    counts = {}
    specifications = (
        ("bridge", "test_wekit_panel_bridge.py", ["--work-dir", str(work / "bridge")],
         r"PASS (\d+) executable production bridge transaction cases", 13),
        ("native", "test_wekit_panel_native_8080.py", [],
           r"PASS production Native8080 \+ WalletBalanceSource \+ DexMethodCache \+ KavaReflector: (\d+) JVM checks", 56),
        ("routes", "test_wekit_panel_routes.py", ["--work-dir", str(work / "routes")],
         r"PASS (\d+) executable production PageLauncher route cases", 17),
    )
    for label, filename, extra, success_pattern, minimum in specifications:
        script = ROOT / "scripts" / filename
        check(script.is_file(), "Missing executable production regression: " + filename)
        command = [sys.executable, "-B", str(script), "--deps", str(output), "--android-jar", str(sdk),
                   "--compiled-classes", str(classes), *extra]
        print(f"RUN actual {label} behavior suite with just-compiled production models/classes", flush=True)
        result = subprocess.run(command, cwd=ROOT, env=environment, timeout=360, text=True, encoding="utf-8",
                                errors="replace", stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        (work / (label + "-tests.log")).write_text(result.stdout, encoding="utf-8")
        print(result.stdout, end="", flush=True)
        check(result.returncode == 0, f"Actual {label} regression failed (exit {result.returncode}); "
              f"see {work / (label + '-tests.log')}")
        marker = re.search(success_pattern, result.stdout)
        check(marker is not None and int(marker[1]) >= minimum,
              f"Actual {label} suite omitted required executable assertions")
        counts[label] = int(marker[1])
    return counts


def run_regressions(output: Path, sdk: Path, sources: list[Path], references: set[tuple[str, str]], work: Path) -> None:
    classes, classpath = compile_sdk(output, sdk, sources, references, work)
    run_models(output, classes, classpath, work)
    counts = run_behavior_suites(output, sdk, classes, work)
    summary = dict(upstream=UPSTREAM, original_ui_files=17, localized_resource_values=570,
                    production_sources=len(sources), pinned_dependency_archives=len(dependencies.load_lock()),
                    original_model_cases=63, lifecycle_cases=4, bridge_cases=counts["bridge"], native_checks=counts["native"],
                    route_cases=counts["routes"])
    summary["android_metadata"] = json.loads((work / "android-metadata.json").read_text(encoding="utf-8"))
    (work / "regression-summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    print(f"WEKIT_PANEL_REGRESSION_PASS ui=17 localizedResources=570 productionSources={len(sources)} "
           f"modelCases=67 bridgeCases={counts['bridge']} nativeChecks={counts['native']} routeCases={counts['routes']}", flush=True)


def main() -> None:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
        sys.stderr.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--static-only", action="store_true")
    parser.add_argument("--reference", type=Path, help="optional WeKit app/src/main/java/dev/ujhhgtg/wekit source root")
    parser.add_argument("--deps", type=Path, default=Path(os.environ.get("WEKIT_PANEL_TEST_DEPS", TOOLS / "wekit-panel-regression")))
    parser.add_argument("--android-jar", type=Path, default=Path(os.environ.get("WEKIT_PANEL_ANDROID_JAR",
                        os.environ.get("ANDROID_JAR", TOOLS / "android-sdk/platforms/android-37.0/android.jar"))))
    parser.add_argument("--work-dir", type=Path, help="retain compiler args/log/classes outside the checkout for inspection")
    args = parser.parse_args()
    manifest = fidelity(args.reference.resolve() if args.reference else None)
    sources = production_sources()
    references = resource_ids(sources, manifest, args.reference.resolve() if args.reference else None)
    if args.static_only:
        print("PASS source/resource checks only; SDK compiler intentionally not invoked", flush=True)
        return
    if args.work_dir:
        work = args.work_dir.resolve()
        check(not work.exists() or not any(work.iterdir()), "Compiler work directory must be new/empty")
        work.mkdir(parents=True, exist_ok=True)
        run_regressions(args.deps.resolve(), args.android_jar.resolve(), sources, references, work)
    else:
        with tempfile.TemporaryDirectory(prefix="wekit-panel-sdk-", dir=os.environ.get("HCHAT_TEST_TMP")) as directory:
            work = Path(directory)
            run_regressions(args.deps.resolve(), args.android_jar.resolve(), sources, references, work)


if __name__ == "__main__":
    main()

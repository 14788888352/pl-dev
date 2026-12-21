"""Fetch the pinned Android/JVM dependencies for the offline Monet regressions.

This prepares test classpaths only. It never invokes Gradle or changes app dependencies.
"""
import argparse
import hashlib
import json
from pathlib import Path
import time
import urllib.request
from zipfile import ZipFile


CENTRAL = 'https://repo.maven.apache.org/maven2/'
GOOGLE = 'https://dl.google.com/dl/android/maven2/'
ARTIFACTS = (
    (CENTRAL, 'io/github/reandroid/ARSCLib/1.4.0/ARSCLib-1.4.0.jar'),
    (CENTRAL, 'com/highcapable/kavaref/kavaref-core/1.1.0/kavaref-core-1.1.0.jar'),
    (CENTRAL, 'com/highcapable/kavaref/kavaref-extension/1.1.0/kavaref-extension-1.1.0.jar'),
    (CENTRAL, 'com/materialkolor/material-kolor-android/5.0.0/material-kolor-android-5.0.0.aar'),
    (CENTRAL, 'com/materialkolor/material-color-utilities-android/5.0.0/material-color-utilities-android-5.0.0.aar'),
    (CENTRAL, 'top/yukonga/miuix/kmp/miuix-android/0.8.8/miuix-android-0.8.8.aar'),
    (GOOGLE, 'androidx/annotation/annotation-jvm/1.10.0/annotation-jvm-1.10.0.jar'),
    (GOOGLE, 'androidx/compose/runtime/runtime-android/1.11.2/runtime-android-1.11.2.aar'),
    (GOOGLE, 'androidx/compose/ui/ui-graphics-android/1.11.2/ui-graphics-android-1.11.2.aar'),
    (GOOGLE, 'androidx/compose/ui/ui-unit-android/1.11.2/ui-unit-android-1.11.2.aar'),
    (GOOGLE, 'androidx/compose/ui/ui-util-android/1.11.2/ui-util-android-1.11.2.aar'),
    (GOOGLE, 'androidx/compose/material3/material3-android/1.5.0-alpha17/material3-android-1.5.0-alpha17.aar'),
    (GOOGLE, 'androidx/collection/collection-jvm/1.5.0/collection-jvm-1.5.0.jar'),
    # Compile the group-bar consumer with the actual Compose plugin and Android APIs.
    (CENTRAL, 'org/jetbrains/kotlin/kotlin-compose-compiler-plugin-embeddable/2.4.0/kotlin-compose-compiler-plugin-embeddable-2.4.0.jar'),
    (GOOGLE, 'androidx/core/core/1.16.0/core-1.16.0.aar'),
    (GOOGLE, 'androidx/core/core-ktx/1.16.0/core-ktx-1.16.0.aar'),
    (GOOGLE, 'androidx/compose/runtime/runtime-annotation-android/1.11.2/runtime-annotation-android-1.11.2.aar'),
    (GOOGLE, 'androidx/lifecycle/lifecycle-common-jvm/2.9.4/lifecycle-common-jvm-2.9.4.jar'),
    (GOOGLE, 'androidx/navigationevent/navigationevent-android/1.0.2/navigationevent-android-1.0.2.aar'),
    (GOOGLE, 'androidx/navigationevent/navigationevent-compose-android/1.0.2/navigationevent-compose-android-1.0.2.aar'),
    *((GOOGLE, f'androidx/compose/{section}/{name}-android/1.11.2/{name}-android-1.11.2.aar')
      for section, names in (('animation', ('animation-core', 'animation')),
                             ('foundation', ('foundation', 'foundation-layout')),
                             ('ui', ('ui', 'ui-geometry', 'ui-text')))
      for name in names),
)


def prepare(output):
    output.mkdir(parents=True, exist_ok=True)
    report = []
    for base, artifact in ARTIFACTS:
        url = base + artifact
        path = output / artifact.rsplit('/', 1)[1]
        for attempt in range(3):
            try:
                with urllib.request.urlopen(url, timeout=90) as response:
                    body = response.read(64 * 1024 * 1024 + 1)
                if not body or len(body) > 64 * 1024 * 1024:
                    raise ValueError('Invalid dependency size: ' + url)
                path.write_bytes(body)
                with ZipFile(path) as archive:
                    if archive.testzip() is not None:
                        raise ValueError('Dependency CRC failure: ' + url)
                    if path.suffix == '.aar':
                        path.with_suffix('.jar').write_bytes(archive.read('classes.jar'))
                break
            except Exception:
                if attempt == 2:
                    raise
                time.sleep(2 * (attempt + 1))
        record = dict(url=url, filename=path.name, size=len(body), sha256=hashlib.sha256(body).hexdigest())
        report.append(record)
        print(f'Prepared {path.name}: {record["sha256"]}', flush=True)
    (output / 'dependencies.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(f'PASS {len(report)} pinned Monet regression dependencies', flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', required=True, type=Path)
    prepare(parser.parse_args().output.resolve())

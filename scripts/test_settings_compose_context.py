#!/usr/bin/env python3
"""Compile full production helper. Android/factory doubles are explicit; no Compose render claimed.
Default also compiles helper against real Android36+37 with project-only ports.
--mutant compiles factory-return-Activity mutation, requires JVM resource-owner exit42.
"""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
from check_folded_header_sdk import compile_kotlin

ROOT=Path(__file__).resolve().parents[1]
SRC=ROOT/'app/src/main/java/t/mma'
HELPER=SRC/'ui/miuix/SettingsComposeContext.kt'
SUPPORTS=SRC/'hooks/items/homesidepanel/original/OriginalHomeSidePanelSettings.kt'
FIX=ROOT/'scripts/fixtures/settings_compose_context'


def supports_source():
    text=SUPPORTS.read_text(encoding='utf-8')
    start=text.index('    fun supports(context: Context): Boolean = runCatching {')
    end=text.index('}.getOrDefault(false)',start)+len('}.getOrDefault(false)')
    return 'package t.mma.hooks.items.homesidepanel.original\nimport android.content.Context\nobject OriginalHomeSidePanelSettings {\n'+text[start:end]+'\n}\n'


def sdk_jars():
    explicit=os.environ.get('WEKIT_PANEL_ANDROID_JAR') or os.environ.get('ANDROID_JAR')
    if explicit:
        jar=Path(explicit)
        if not jar.is_file(): raise FileNotFoundError(f'Explicit Android jar missing: {jar}')
        return {jar.parent.name:jar}
    candidates=[]
    for value in (os.environ.get('ANDROID_HOME'),os.environ.get('ANDROID_SDK_ROOT')):
        if value:
            p=Path(value)
            candidates.extend([p] if p.is_file() else p.glob('platforms/*/android.jar'))
    candidates.extend((ROOT.parent/'.toolchain/android-sdk/platforms').glob('*/android.jar'))
    found={}
    for jar in candidates:
        if jar.is_file():
            if jar.parent.name.startswith('android-36'): found[36]=jar
            if jar.parent.name.startswith('android-37'): found[37]=jar
    if not found:
        raise FileNotFoundError('Supply installed Android36/37 via ANDROID_HOME/ANDROID_JAR; no download performed')
    return found


def wiring_contracts():
    callers={
        'shell': SRC/'ui/miuix/MiuixSettingsPage.kt',
        'session': SRC/'hooks/items/homesidepanel/original/OriginalHomeSidePanelSession.kt',
        'toolbar': SRC/'hooks/items/homesidepanel/original/OriginalHomeSidePanelToolbar.kt',
    }
    def validate(name,text):
        assert 'LocalContext provides activity' in text,f'{name}: business Activity LocalContext missing'
        if name=='shell':
            for item in ('val viewContext = settingsComposeViewContext(activity)', 'ComposeView(viewContext)',
                         'val resourceConfiguration = LocalConfiguration.current',
                         'remember(viewContext, resourceConfiguration) { viewContext.resources }',
                         'LocalResources provides moduleResources'):
                assert item in text,f'{name}: missing {item}'
        else:
            assert 'ComposeView(settingsComposeViewContext(activity))' in text,f'{name}: helper not used at View construction'
    for name,path in callers.items():
        text=path.read_text(encoding='utf-8'); validate(name,text)
        mutations=[('LocalContext provides activity','LocalContext provides viewContext')]
        if name=='shell': mutations += [('LocalResources provides moduleResources','LocalResources provides activity.resources'),('remember(viewContext, resourceConfiguration)','remember(viewContext)')]
        else: mutations += [('ComposeView(settingsComposeViewContext(activity))','ComposeView(activity)')]
        for old,new in mutations:
            try: validate(name,text.replace(old,new))
            except AssertionError: pass
            else: raise AssertionError(f'{name}: source contract mutant survived {old}')
    print('PASS source wiring contracts: three callers, Activity LocalContext, shell configuration/LocalResources and negative checks',flush=True)


def main():
    parser=argparse.ArgumentParser(); parser.add_argument('--mutant',action='store_true'); args=parser.parse_args()
    wiring_contracts()
    original=HELPER.read_bytes(); support_original=SUPPORTS.read_bytes()
    with tempfile.TemporaryDirectory(prefix='settingscontext') as tmp:
        work=Path(tmp); behavior=work/'behavior'; behavior.mkdir()
        fixture_files=[]
        for source in FIX.iterdir():
            if source.suffix in ('.java','.kt'):
                target=behavior/source.name; target.write_bytes(source.read_bytes()); fixture_files.append(target)
        support=behavior/'Supports.kt'; support.write_text(supports_source(),encoding='utf-8')
        production=HELPER
        if args.mutant:
            text=original.decode('utf-8'); site='SettingsComposeResourceContext(activity) else activity'
            assert text.count(site)==1,'mutation site changed'
            production=behavior/'SettingsComposeContext.kt'
            production.write_text(text.replace(site,'activity else activity'),encoding='utf-8')
        java,stdlib,output=compile_kotlin(behavior,[production,support,*fixture_files])
        javac=Path(java).with_name('javac.exe' if os.name=='nt' else 'javac')
        subprocess.run([str(javac),'-encoding','UTF-8','-cp',os.pathsep.join(map(str,[output,stdlib])),'-d',str(output),*[str(p) for p in fixture_files if p.suffix=='.java']],check=True,timeout=60)
        result=subprocess.run([java,'-cp',os.pathsep.join(map(str,[output,stdlib])),'t.mma.ui.miuix.ChecksKt'],timeout=30)
        if args.mutant:
            assert result.returncode==42,f'Compiled mutant needs dedicated owner42, got {result.returncode}'
            print('PASS compiled return-Activity mutant rejected by owner42',flush=True)
        else:
            result.check_returncode()
        for version,android in sdk_jars().items():
            folder=work/f'sdk{version}'; folder.mkdir()
            ports=folder/'Ports.kt'
            ports.write_text(supports_source()+'\nfun homeSidePanelModuleContext(host:Context):Context = error("external validated module factory")\n',encoding='utf-8')
            compile_kotlin(folder,[HELPER,ports],[android])
            print(f'PASS full production helper Android SDK{version} compile (no Android platform doubles)',flush=True)
    assert HELPER.read_bytes()==original and SUPPORTS.read_bytes()==support_original,'production changed during run'
    print('SHA256 helper',hashlib.sha256(original).hexdigest(),flush=True)


if __name__=='__main__': main()

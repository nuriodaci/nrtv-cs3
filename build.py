"""Build just NRTV.cs3 with JDK 17+ and Python 3.10+ (no Android SDK install)."""
import concurrent.futures
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parent
BUILD = ROOT / 'build'
DEPS = BUILD / 'deps'
OUT = ROOT / 'dist'
MAVEN = 'https://repo.maven.apache.org/maven2'
CS = '744105c80e'
KOTLIN = '2.3.0'

def jar(group, artifact, version):
    return f"{MAVEN}/{group.replace('.', '/')}/{artifact}/{version}/{artifact}-{version}.jar"

urls = {f'{a}.jar': jar('org.jetbrains.kotlin', a, KOTLIN) for a in (
    'kotlin-compiler-embeddable', 'kotlin-daemon-embeddable', 'kotlin-stdlib', 'kotlin-script-runtime')}
urls.update({
    'reflect.jar': jar('org.jetbrains.kotlin', 'kotlin-reflect', '1.6.10'),
    'annotations.jar': jar('org.jetbrains', 'annotations', '13.0'),
    'coroutines.jar': jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm', '1.8.0'),
    # org.json is built into Android; use its API for compilation and JVM tests only.
    'android-json.jar': jar('com.vaadin.external.google', 'android-json', '0.0.20131108.vaadin1'),
    'jsoup.jar': jar('org.jsoup', 'jsoup', '1.18.3'),
    'okhttp.jar': jar('com.squareup.okhttp3', 'okhttp', '4.12.0'),
    'okio.jar': jar('com.squareup.okio', 'okio-jvm', '3.6.0'),
    'cloudstream.aar': f'https://jitpack.io/com/github/recloudstream/cloudstream/library-android/{CS}/library-android-{CS}.aar',
    'r8.jar': 'https://dl.google.com/dl/android/maven2/com/android/tools/r8/8.13.25/r8-8.13.25.jar',
})


def fetch(name):
    path = DEPS / name
    if not path.is_file():
        print('Downloading', name, flush=True)
        with urllib.request.urlopen(urls[name], timeout=100) as response, path.with_suffix('.tmp').open('wb') as f:
            shutil.copyfileobj(response, f)
        path.with_suffix('.tmp').replace(path)
    return hashlib.sha256(path.read_bytes()).hexdigest()


def cp(paths):
    return os.pathsep.join(map(str, paths))


def run(*args):
    subprocess.run(['java', *map(str, args)], check=True, cwd=ROOT)


def main():
    DEPS.mkdir(parents=True, exist_ok=True)
    OUT.mkdir(exist_ok=True)
    with concurrent.futures.ThreadPoolExecutor(4) as pool:
        digests = dict(zip(urls, pool.map(fetch, urls)))
    lock = ROOT / 'deps.sha256.json'
    if sys.argv[1:] == ['--update-lock']:
        lock.write_text(json.dumps(digests, indent=2, sort_keys=True) + '\n', encoding='utf-8', newline='\n')
        return
    expected = json.loads(lock.read_text(encoding='utf-8'))
    if digests != expected:
        sys.exit('Dependency checksum mismatch: ' + ', '.join(k for k in digests if digests[k] != expected.get(k)))
    with zipfile.ZipFile(DEPS / 'cloudstream.aar') as aar:
        (DEPS / 'cloudstream.jar').write_bytes(aar.read('classes.jar'))
    libs = [DEPS / (n + '.jar') for n in ('kotlin-stdlib','annotations','coroutines','android-json','jsoup','okhttp','okio','cloudstream')]
    tools = [DEPS / n for n in urls if n.startswith('kotlin-') or n in ('reflect.jar','annotations.jar','coroutines.jar')]
    plugin = BUILD / 'NRTV.jar'
    def compile_kt(dest, files, extra=()):
        run('-cp', cp(tools), 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
            '-jvm-target', '1.8', '-Xlambdas=class', '-Xsam-conversions=class',
            '-classpath', cp([*libs, *extra]), '-d', dest, *files)
    compile_kt(plugin, sorted((ROOT / 'src').glob('*.kt')))
    dex = BUILD / 'dex'
    if dex.exists(): shutil.rmtree(dex)
    dex.mkdir()
    java_props = subprocess.run(['java','-XshowSettings:properties','-version'], capture_output=True, text=True, check=True).stderr
    java_home = next(l.split(' = ',1)[1] for l in java_props.splitlines() if 'java.home = ' in l)
    run('-cp', DEPS / 'r8.jar', 'com.android.tools.r8.D8', '--release', '--min-api', '23',
        '--lib', java_home, *[a for lib in libs for a in ('--classpath', lib)],
        '--output', dex, plugin)
    manifest = json.loads((ROOT / 'manifest.json').read_text(encoding='utf-8'))
    with zipfile.ZipFile(BUILD / 'NRTV.cs3', 'w', compression=zipfile.ZIP_DEFLATED) as z:
        z.writestr('manifest.json', json.dumps(manifest))
        data = (dex / 'classes.dex').read_bytes()
        if not data.startswith(b'dex\n') or ('L' + manifest['pluginClassName'].replace('.', '/') + ';').encode() not in data:
            sys.exit('DEX entry point does not match manifest')
        z.writestr('classes.dex', data)
    shutil.copyfile(BUILD / 'NRTV.cs3', OUT / 'NRTV.cs3')
    print(OUT / 'NRTV.cs3')
    if '--test' in sys.argv:
        tests = BUILD / 'tests.jar'
        compile_kt(tests, sorted((ROOT / 'test').glob('*.kt')), [plugin])
        run('-cp', cp([tests,plugin,*libs]), 'tr.nrtv.TestKt', *sys.argv[sys.argv.index('--test')+1:])

if __name__ == '__main__':
    main()

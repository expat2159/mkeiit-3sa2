#!/usr/bin/env python3
"""Build a test APK with Android SDK + ECJ, without Gradle or Android Studio."""
import argparse
import re
from pathlib import Path
import subprocess
import zipfile
import shutil

p=argparse.ArgumentParser()
p.add_argument('--sdk', required=True)
p.add_argument('--ecj', required=True, help='Path to ecj-3.38.0.jar')
p.add_argument('--unsigned', action='store_true', help='Stop at build/aligned.apk for release signing')
args=p.parse_args()
root=Path(__file__).resolve().parent
gradle=(root/'app/build.gradle').read_text()
min_sdk=re.search(r'^\s*minSdk\s+(\d+)',gradle,re.M)[1]
target_sdk=re.search(r'^\s*targetSdk\s+(\d+)',gradle,re.M)[1]
compile_sdk=re.search(r'^\s*compileSdk\s+(\d+)',gradle,re.M)[1]
version_code=re.search(r'^\s*versionCode\s+(\d+)',gradle,re.M)[1]
version_name=re.search(r"^\s*versionName\s+'([^']+)'",gradle,re.M)[1]
sdk=Path(args.sdk).resolve()
ecj=Path(args.ecj).resolve()
tools=sdk/'build-tools/35.0.0'
android=sdk/f'platforms/android-{compile_sdk}/android.jar'
build=root/'build'
dist=root/'dist'
build.mkdir(exist_ok=True)
dist.mkdir(exist_ok=True)
classes=build/'classes'
if classes.exists(): shutil.rmtree(classes)
classes.mkdir(exist_ok=True)
def run(*cmd):
    subprocess.run([str(c) for c in cmd],cwd=root,check=True)
generated=build/'generated-resources'
generated.mkdir(exist_ok=True)
run(tools/'aapt2','compile','--dir',root/'app/src/main/res','-o',build/'resources.zip')
manifest=build/'AndroidManifest.xml'
manifest.write_text((root/'app/src/main/AndroidManifest.xml').read_text().replace('<manifest ', '<manifest package="ru.mkeiit.schedule" ',1))
run(tools/'aapt2','link','-o',build/'base.apk','-I',android,'--manifest',manifest,
    '-A',root/'app/src/main/assets','--version-code',version_code,'--version-name',version_name,'--min-sdk-version',min_sdk,'--target-sdk-version',target_sdk,'--java',generated,build/'resources.zip')
run('java','-jar',ecj,'-1.8','-encoding','UTF-8','-bootclasspath',str(android)+':'+str(tools/'core-lambda-stubs.jar'),
    '-cp',root/'app/libs/jsoup-1.18.3.jar','-d',classes,generated/'ru/mkeiit/schedule/R.java',*sorted((root/'app/src/main/java').rglob('*.java')))
with zipfile.ZipFile(build/'classes.jar','w') as jar:
    for f in sorted(classes.rglob('*.class')): jar.write(f,f.relative_to(classes))
run(tools/'d8','--lib',android,'--min-api',min_sdk,'--output',build,build/'classes.jar',root/'app/libs/jsoup-1.18.3.jar')
with zipfile.ZipFile(build/'base.apk','a',zipfile.ZIP_DEFLATED) as apk:
    for f in build.glob('classes*.dex'): apk.write(f,f.name)
run(tools/'zipalign','-f','4',build/'base.apk',build/'aligned.apk')
if args.unsigned:
    print(build/'aligned.apk')
    raise SystemExit(0)
key=build/'test-signing.keystore'
if not key.exists():
    run('keytool','-genkeypair','-keystore',key,'-storepass','android','-keypass','android','-alias','androiddebugkey',
        '-dname','CN=3SA2 Test Build','-keyalg','RSA','-keysize','2048','-validity','10000')
output=dist/f'3SA2-raspisanie-{version_name}.apk'
run(tools/'apksigner','sign','--ks',key,'--ks-pass','pass:android','--key-pass','pass:android','--out',output,build/'aligned.apk')
run(tools/'apksigner','verify','--verbose',output)
print(output)

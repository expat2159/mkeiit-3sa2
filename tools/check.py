#!/usr/bin/env python3
"""Run the independent Android, Java and Python checks from the Git checkout."""

import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
JAR = 'app/libs/jsoup-1.18.3.jar'
ANDROID_TASKS = [':app:' + name for name in (
    'assembleDebug', 'assembleRelease', 'testDebugUnitTest', 'testReleaseUnitTest',
    'lintDebug', 'lintRelease')]


def run(name, command):
    report = ROOT / 'build' / 'checks' / (name + '.log')
    with report.open('w', encoding='utf-8') as output:
        try:
            result = subprocess.run(command, cwd=ROOT, stdout=output, stderr=subprocess.STDOUT)
            success = result.returncode == 0
        except OSError as error:
            print(error, file=output)
            success = False
    print('PASS' if success else 'FAIL', name, report.relative_to(ROOT), flush=True)
    if not success:
        print('\n'.join(report.read_text(encoding='utf-8', errors='replace').splitlines()[-25:]), flush=True)
    return success


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jobs', type=int, default=3, help='maximum concurrent processes')
    parser.add_argument('--java-only', action='store_true', help='run standalone Java tests without Gradle or Git')
    parser.add_argument('--gradle-args', nargs=argparse.REMAINDER, default=[], help='extra Gradle flags (must be last)')
    args = parser.parse_args()
    if args.jobs < 1:
        parser.error('--jobs must be positive')
    (ROOT / 'build' / 'checks').mkdir(parents=True, exist_ok=True)
    results = []
    with tempfile.TemporaryDirectory(dir=ROOT / 'build') as temp:
        classes = Path(temp) / 'classes'
        classes.mkdir()
        sources = sorted((ROOT / 'tests').glob('*.java'))
        sourcepath = os.pathsep.join(('tests/android-fakes', 'app/src/main/java'))
        with ThreadPoolExecutor(args.jobs) as pool:
            compile_tests = pool.submit(run, 'javac', ['javac', '-encoding', 'UTF-8', '-sourcepath',
                                        sourcepath, '-cp', JAR, '-d', classes, *sources])
            pending = []
            if not args.java_only:
                # A single Gradle invocation owns app/build. Continue other tasks on a failure.
                pending.append(pool.submit(run, 'android', [
                    'gradle', '--continue', *args.gradle_args, *ANDROID_TASKS]))
                pending.append(pool.submit(run, 'python', [
                    sys.executable, '-m', 'unittest', 'discover', '-s', 'tests', '-p', '*Test.py']))
            compiled = compile_tests.result()
            results.append(compiled)
            if compiled:
                java = ['java', '-Djava.io.tmpdir=' + temp, '-cp', os.pathsep.join((str(classes), JAR))]
                for test in sorted(classes.rglob('*Test.class')):
                    name = '.'.join(test.relative_to(classes).with_suffix('').parts)
                    pending.append(pool.submit(run, test.stem, [*java, name]))
            for future in as_completed(pending):
                results.append(future.result())
        if compiled:
            # Measure only after the workers finish, without competing builds.
            results.append(run('RefreshLatencyBenchmark', [*java, 'ru.mkeiit.schedule.RefreshLatencyBenchmark']))
    print(f'{sum(results)}/{len(results)} checks passed')
    return 0 if all(results) else 1


if __name__ == '__main__':
    sys.exit(main())

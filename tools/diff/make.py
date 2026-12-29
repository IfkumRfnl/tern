"""Makes fixtures/diff: a synthetic repository before and after, the patch git writes for it with T3's arguments
(apps/server/src/vcs/GitVcsDriver.ts diffCheckpoints at 58a4e59), and git's own counts. Run from the project's root.
No configuration of the user is read; the repository is in a folder of its own and deleted afterwards."""
import os
import shutil
import subprocess
import tempfile

OUT = 'fixtures/diff'
ROOT = os.path.abspath('build/diff-fixture')
ENV = {'SystemRoot': os.environ['SystemRoot'], 'PATH': os.environ['PATH'], 'HOME': ROOT, 'USERPROFILE': ROOT, 'TEMP': tempfile.gettempdir(),
       'GIT_CONFIG_GLOBAL': os.devnull, 'GIT_CONFIG_SYSTEM': os.devnull, 'GIT_CONFIG_NOSYSTEM': '1', 'GIT_CEILING_DIRECTORIES': os.path.abspath('build'),
       'GIT_AUTHOR_NAME': 'x', 'GIT_AUTHOR_EMAIL': 'x@example.invalid', 'GIT_COMMITTER_NAME': 'x', 'GIT_COMMITTER_EMAIL': 'x@example.invalid'}


def git(*a):
    r = subprocess.run(['git', *a], cwd=ROOT, env=ENV, capture_output=True)
    assert r.returncode in (0, 1), (a, r.stderr)
    return r.stdout


def put(files):
    for name, data in files.items():
        p = os.path.join(ROOT, *name.split('/'))
        os.makedirs(os.path.dirname(p), exist_ok=True)
        open(p, 'wb').write(data if isinstance(data, bytes) else data.encode())


numbered = [f'line {i}' for i in range(1, 121)]
BEFORE = {
    'src/one.kt': '\n'.join(numbered) + '\n',
    'sql/query.sql': 'select 1;\n-- a/comment\n-- drop it\n++ odd\nselect 2;\n',
    'one two b/three four.txt': 'a\nb\n',
    'café/файл.md': 'old\n',
    'gone.txt': 'one\ntwo',
    'noend.txt': 'first\nlast',
    'picture.bin': bytes(range(256)) * 4,
    'moved/from.txt': '\n'.join(f'kept {i}' for i in range(40)) + '\n',
    'same/from.txt': '\n'.join(f'whole {i}' for i in range(40)) + '\n',
    'crlf.txt': 'a\r\nb\r\nc\r\n',
    'blank.txt': 'a\n\n\nb\n',
    'empty-gone.txt': '',
}
AFTER = {
    'src/one.kt': '\n'.join(['zero'] + numbered[:29] + ['line thirty'] + numbered[30:80] + numbered[84:119] + ['line 120', 'end']) + '\n',
    'sql/query.sql': 'select 1;\n++ b/added\nselect 2;\n-- new\n',
    'one two b/three four.txt': 'a\nc\n',
    'café/файл.md': 'new\n',
    'noend.txt': 'first\nlast one',
    'picture.bin': bytes(range(255, -1, -1)) * 4,
    'moved/to here.txt': '\n'.join(f'kept {i}' for i in range(39)) + '\nchanged\n',
    'same/to.txt': '\n'.join(f'whole {i}' for i in range(40)) + '\n',
    'crlf.txt': 'a\r\nB\r\nc\r\n',
    'blank.txt': 'a\n\nx\n\nb\n',
    'new.txt': 'fresh\nand more\n',
    'empty-new.txt': '',
    'run.sh': '#!/bin/sh\n',
}

shutil.rmtree(ROOT, ignore_errors=True)
os.makedirs(ROOT)
git('init', '-q')
git('config', 'core.autocrlf', 'false')
put(BEFORE)
git('add', '-A')
git('commit', '-q', '-m', 'before')
for name in BEFORE:
    if name not in AFTER:
        os.remove(os.path.join(ROOT, *name.split('/')))
put(AFTER)
git('add', '-A')
git('update-index', '--chmod=+x', 'crlf.txt')
git('commit', '-q', '-m', 'after')
ARGS = ['-c', 'diff.relative=false', '-c', 'diff.suppressBlankEmpty=false', 'diff']
TAIL = ['--no-color', '--no-ext-diff', '--no-textconv', '--submodule=short', '--src-prefix=a/', '--dst-prefix=b/', 'HEAD~1', 'HEAD']
shutil.rmtree(OUT, ignore_errors=True)
os.makedirs(OUT)
open(f'{OUT}/mixed.patch', 'wb').write(git(*ARGS, '--patch', *TAIL))
open(f'{OUT}/mixed.numstat', 'wb').write(git(*ARGS, '--numstat', *TAIL))
open(f'{OUT}/mixed.status', 'wb').write(git('-c', 'core.quotepath=false', 'diff', '--name-status', '-z', 'HEAD~1', 'HEAD'))
# Whole files as context: both sides can be put together again from the patch alone.
open(f'{OUT}/whole.patch', 'wb').write(git(*ARGS, '--patch', '-U100000', *TAIL))
for side, files in (('old', BEFORE), ('new', AFTER)):
    for name in ('src/one.kt', 'sql/query.sql', 'noend.txt', 'crlf.txt', 'blank.txt'):
        p = f'{OUT}/{side}/{name}'
        os.makedirs(os.path.dirname(p), exist_ok=True)
        open(p, 'wb').write(files[name].encode())


def remove(f, p, _):
    os.chmod(p, 0o700)
    f(p)


shutil.rmtree(ROOT, onerror=remove)
print(sorted(os.listdir(OUT)))

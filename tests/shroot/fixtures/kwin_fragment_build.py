"""Stage private KWin sources and compile their fragments with compiler-owned dependencies."""
from contextlib import contextmanager
import filecmp
import hashlib
from pathlib import Path
import shlex
import tempfile


@contextmanager
def staged_tree(destination):
    """Keep unchanged inputs' timestamps and retire files no longer generated."""
    destination.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=destination.parent) as temporary:
        incoming = Path(temporary)
        yield incoming
        files = {p.relative_to(incoming) for p in incoming.rglob('*') if p.is_file()}
        for relative in files:
            src, dst = incoming / relative, destination / relative
            if not dst.is_file() or not filecmp.cmp(src, dst, shallow=False):
                dst.parent.mkdir(parents=True, exist_ok=True)
                src.replace(dst)
        for dst in destination.rglob('*'):
            if dst.is_file() and dst.relative_to(destination) not in files:
                dst.unlink()


def ninja_path(value):
    return str(value).replace('$', '$$').replace(' ', '$ ').replace(':', '$:')


class FragmentBuild:
    def __init__(self, objects, build_directory):
        self.objects = objects
        self.build_directory = build_directory
        self.rules = ['builddir = ' + ninja_path(objects), 'rule compile',
                      '  command = $compile -MD -MF $out.d -c $in -o $out',
                      '  depfile = $out.d', '  deps = gcc', '  description = KWIN_COMPILE $in']

    def add(self, path, compiler, options):
        # Qt and KWin may use the same basename in different source directories.
        key = hashlib.sha256(str(path).encode()).hexdigest()
        output = self.objects / (path.name + '.' + key + '.o')
        command = shlex.join([compiler, *options]).replace('$', '$$')
        self.rules.extend([f'build {ninja_path(output)}: compile {ninja_path(path)}',
                           '  compile = ' + command])
        return str(output)

    def build(self, run):
        self.objects.mkdir(exist_ok=True)
        manifest = self.objects / 'fragments.ninja'
        manifest.write_text('\n'.join(self.rules) + '\n')
        # Relative flags and compiler-reported dependencies belong to KWin's build directory.
        log = run(['ninja', '-C', str(self.build_directory), '-f', str(manifest), '-j1'], capture=True)
        return sum('KWIN_COMPILE ' in line for line in log.splitlines())

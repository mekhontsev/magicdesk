"""Resolve compiler inputs in the guest using the installer's selected prefix."""
from pathlib import Path
import re
import shlex


def build_cache(component, version, required, *, root=Path('/')):
    profiles = {'kwin': 'plasma-kwin.sh', 'weston': 'weston.sh'}
    profile = root / 'etc/magicdesk' / profiles[component]
    cache = root / 'var/cache/magicdesk' / component
    identity = re.compile(re.escape(version) + '-[0-9a-f]{64}')
    try:
        contents = profile.read_text()
    except FileNotFoundError:
        candidates = [path for path in cache.glob(version + '-*')
                      if identity.fullmatch(path.name) and (path / required).is_file()]
        if len(candidates) == 1:
            return candidates[0]
        raise ValueError(f'Expected one usable {component} {version} build without {profile}; found {len(candidates)}')
    fields = shlex.split(contents, comments=True)
    key = component + '_prefix='
    if len(fields) != 1 or not fields[0].startswith(key):
        raise ValueError(f'No installer prefix in {profile}')
    prefix = Path(fields[0][len(key):])
    if prefix.parent != Path('/opt/magicdesk') / component or not identity.fullmatch(prefix.name):
        raise ValueError(f'Unexpected {component} {version} prefix in {profile}: {prefix}')
    selected = cache / prefix.name
    if not (selected / required).is_file():
        raise FileNotFoundError(selected / required)
    return selected

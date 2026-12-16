#!/usr/bin/env python3
# Unless explicitly stated otherwise, all files in this repository are licensed under the
# Apache License Version 2.0. This product includes software developed at Datadog
# (https://www.datadoghq.com/). Copyright 2025-Present Datadog, Inc.
"""Fetch pinned snapshots of shared fixtures into git-ignored folders; never edit imported files.

ci/feature-flags-precomputed-fixtures.json lists sources. Each source has a repository path prefix, a destination,
its own upstream commit SHA, a format, an optional file map, and an optional repository (default:
ffe-system-test-data). This SDK repository commits only those pins.
The default mode materializes every pin; --update moves each ffe-system-test-data pin, except a source with
"update": false. That source keeps its pin until someone repins it by hand (for example a pin to an unmerged
upstream branch). A source in another repository keeps its pin: one --ref names a commit of one repository.
--only selects a source, and can repeat, so that each Gradle module fetches only the sources that its tests read.
"""
import argparse
import base64
import hashlib
import json
import os
import re
import subprocess
import tempfile
import time
import uuid
from pathlib import Path

REPOSITORY = 'https://github.com/DataDog/ffe-system-test-data.git'
REPOSITORY_PATTERN = r'https://github\.com/DataDog/[A-Za-z0-9._-]+\.git'
# "precomputed-assignments" imports cases with extracted responses and an index; "tree" copies every file under path;
# "base64-field" imports each file of the file map, a JSON file, as the bytes of its base64 string at "field".
FORMATS = {'precomputed-assignments', 'tree', 'base64-field'}
PRECOMPUTED = {
    'name': 'precomputed-assignments',
    'format': 'precomputed-assignments',
    'path': 'precomputed-assignments/',
    'files': {
        'schemas/precomputed-assignment.schema.json': 'schema.json',
        'precomputed-assignments/README.md': 'README.md',
        'LICENSE': 'LICENSE',
        'NOTICE': 'NOTICE',
    },
}
# Finder metadata is ignored; any other unexpected file still fails.
IGNORED_NAMES = {'.DS_Store'}
FETCH_ATTEMPTS = 3
FETCH_TIMEOUT_SECONDS = 120


def git(source, *args):
    return subprocess.check_output(['git', '-C', str(source), *args])


def repository(spec):
    """Returns the Git URL of the source: ffe-system-test-data unless the source names another repository."""
    return spec.get('repository', REPOSITORY)


def base64_field(content, field, path):
    """Returns the bytes of the base64 string at the dotted field of a JSON file."""
    value = json.loads(content)
    for key in field.split('.'):
        if not isinstance(value, dict) or key not in value:
            raise ValueError(f'Missing {field} in {path}')
        value = value[key]
    if not isinstance(value, str):
        raise TypeError(f'{field} in {path} must be a base64 string')
    return base64.b64decode(value, validate=True)


def response_bytes(content):
    """Extract the top-level response without re-encoding any numeric token."""
    text = content.decode('utf-8')
    decoder = json.JSONDecoder()
    position = text.index('{') + 1
    while True:
        while text[position].isspace() or text[position] == ',':
            position += 1
        if text[position] == '}':
            raise ValueError('Fixture is missing response')
        key, position = decoder.raw_decode(text, position)
        while text[position].isspace():
            position += 1
        if text[position] != ':':
            raise ValueError('Invalid fixture object')
        position += 1
        while text[position].isspace():
            position += 1
        start = position
        _, position = decoder.raw_decode(text, position)
        if key == 'response':
            return text[start:position].encode('utf-8') + b'\n'


def snapshot(source, ref, spec=PRECOMPUTED):
    if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._/-]*', ref) or '..' in ref:
        raise ValueError('Invalid fixture revision')
    sha = git(source, 'rev-parse', '--verify', ref + '^{commit}').decode().strip()
    if not re.fullmatch(r'[0-9a-f]{40}', sha):
        raise ValueError('Expected a full source commit SHA')
    prefix = spec['path']
    files = spec.get('files', {})
    precomputed = spec['format'] == 'precomputed-assignments'
    result = {}
    for entry in git(source, 'ls-tree', '-rz', '--full-tree', sha).split(b'\0'):
        if not entry:
            continue
        metadata, raw_path = entry.split(b'\t', 1)
        path = raw_path.decode()
        # An explicit file mapping wins over the target that the source path gives.
        target = files.get(path)
        if target is None:
            if precomputed and path.startswith(prefix + 'cases/') and path.endswith('.json'):
                target = path[len(prefix):]
            elif spec['format'] == 'tree' and path.startswith(prefix):
                target = path[len(prefix):]
        if target is None:
            continue
        mode, kind, blob = metadata.decode().split()
        # A tree source may carry generator scripts; the copy keeps their bytes but not the executable bit.
        modes = {'100644'} if precomputed else {'100644', '100755'}
        if mode not in modes or kind != 'blob':
            raise ValueError('Fixture entries must be ordinary files: ' + path)
        result[target] = git(source, 'cat-file', 'blob', blob)
    if not result or not all(p in result for p in files.values()):
        raise ValueError('Missing or empty fixture source: ' + spec['name'])
    if spec['format'] == 'base64-field':
        for path, target in files.items():
            result[target] = base64_field(result[target], spec['field'], path)
    if not precomputed:
        return _with_provenance(result, sha, spec)
    cases = sorted(p for p in result if p.startswith('cases/'))
    if not cases:
        raise ValueError('Missing or empty precomputed fixture corpus')
    for path in cases:
        data = json.loads(result[path])
        if not isinstance(data, dict) or data.get('name') != Path(path).stem:
            raise ValueError('Invalid fixture identity: ' + path)
        if not isinstance(data.get('evaluations'), list):
            raise TypeError('Missing evaluations: ' + path)
        result['responses/' + path] = response_bytes(result[path])
    result['index.json'] = (json.dumps(cases, indent=2) + '\n').encode()
    return _with_provenance(result, sha, spec)


def source_spec(spec):
    """Returns the source fields that select and shape the imported files."""
    result = {'format': spec['format'], 'path': spec['path'], 'files': spec.get('files', {})}
    if 'field' in spec:
        result['field'] = spec['field']
    return result


def _with_provenance(result, sha, spec):
    result['SOURCE.json'] = (json.dumps({
        'repository': repository(spec),
        'commit': sha,
        'source': source_spec(spec),
        'files': {p: hashlib.sha256(v).hexdigest() for p, v in sorted(result.items())},
    }, indent=2) + '\n').encode()
    return result


def read_snapshot(destination):
    if not destination.exists():
        return {}
    result = {}
    for path in destination.rglob('*'):
        if path.is_symlink():
            raise ValueError('Snapshot must not contain symbolic links')
        if path.is_file() and path.suffix != '.meta' and path.name not in IGNORED_NAMES:
            result[path.relative_to(destination).as_posix()] = path.read_bytes()
    return result


def verify(destination, spec=PRECOMPUTED):
    content = read_snapshot(destination)
    metadata = json.loads(content.pop('SOURCE.json'))
    if metadata['repository'] != repository(spec) or not re.fullmatch(r'[0-9a-f]{40}', metadata['commit']):
        raise ValueError('Invalid source provenance')
    if metadata.get('source') != source_spec(spec):
        raise ValueError(f"Snapshot was imported with a different {spec['name']} source specification; "
                         'run without --verify')
    hashes = {p: hashlib.sha256(v).hexdigest() for p, v in sorted(content.items())}
    if hashes != metadata['files']:
        raise ValueError('Snapshot content differs from its recorded checksums')
    if spec['format'] != 'precomputed-assignments':
        if not content:
            raise ValueError('Missing or empty fixture source: ' + spec['name'])
        print(f"Verified {len(content)} {spec['name']} files at {metadata['commit']}")
        return
    cases = sorted(p for p in content if p.startswith('cases/') and p.endswith('.json'))
    if not cases or json.loads(content['index.json']) != cases:
        raise ValueError('Missing, empty, or stale fixture index')
    print(f"Verified {len(cases)} fixtures at {metadata['commit']}")


def fetch(source, ref, url=REPOSITORY):
    for attempt in range(1, FETCH_ATTEMPTS + 1):
        try:
            subprocess.run(['git', '-C', str(source), 'fetch', '-q', '--depth=1', url, ref],
                           check=True, timeout=FETCH_TIMEOUT_SECONDS)
            return
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            if attempt == FETCH_ATTEMPTS:
                raise
            time.sleep(2 ** attempt)


def unity_metadata(destination):
    for asset in sorted(destination.rglob('*')):
        if asset.suffix == '.meta' or asset.name in IGNORED_NAMES:
            continue
        meta = asset.with_name(asset.name + '.meta')
        if not meta.exists():
            guid = uuid.uuid5(uuid.NAMESPACE_URL, 'ffe-precomputed/' + asset.relative_to(destination).as_posix()).hex
            folder = 'folderAsset: yes\n' if asset.is_dir() else ''
            importer = 'DefaultImporter' if asset.is_dir() or asset.suffix != '.json' else 'TextScriptImporter'
            meta.write_text(f'fileFormatVersion: 2\nguid: {guid}\n{folder}{importer}:\n  externalObjects: {{}}\n  userData:\n  assetBundleName:\n  assetBundleVariant:\n')


def write_snapshot(destination, after):
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.precompute-', dir=destination.parent) as staging:
        staged = Path(staging) / 'snapshot'
        staged.mkdir()
        for path, content in after.items():
            output = staged / path
            output.parent.mkdir(parents=True, exist_ok=True)
            output.write_bytes(content)
        # Preserve Unity's existing asset identities when refreshing a snapshot.
        if destination.exists():
            for meta in destination.rglob('*.meta'):
                rel = meta.relative_to(destination)
                asset = staged / str(rel)[:-5]
                if asset.exists():
                    (staged / rel).write_bytes(meta.read_bytes())
            backup = Path(staging) / 'previous'
            destination.rename(backup)
            try:
                staged.rename(destination)
            except BaseException:
                backup.rename(destination)
                raise
        else:
            staged.rename(destination)


def sources(config):
    """Validates the manifest; every source keeps its own pin."""
    entries = config.get('sources')
    if not isinstance(entries, list) or not entries:
        raise ValueError('ci/feature-flags-precomputed-fixtures.json must list at least one source')
    names = set()
    destinations = set()
    for entry in entries:
        if not isinstance(entry, dict) or entry.get('format') not in FORMATS:
            raise ValueError('Each source must declare a supported format')
        name, path = entry.get('name'), entry.get('path')
        if not isinstance(name, str) or not re.fullmatch(r'[a-z0-9][a-z0-9-]*', name) or name in names:
            raise ValueError('Each source needs a unique lowercase name')
        if not isinstance(path, str) or not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._/-]*/', path) or '..' in path:
            raise ValueError('Source path must be a repository folder ending with /: ' + name)
        if not isinstance(entry.get('commit'), str) or not re.fullmatch(r'[0-9a-f]{40}', entry['commit']):
            raise ValueError('Source must pin a full upstream commit SHA: ' + name)
        files = entry.get('files', {})
        if not isinstance(files, dict) or not all(isinstance(k, str) and isinstance(v, str) for k, v in files.items()):
            raise ValueError('Source file map must map upstream paths to destination paths: ' + name)
        if not isinstance(repository(entry), str) or not re.fullmatch(REPOSITORY_PATTERN, repository(entry)):
            raise ValueError('Source repository must be a DataDog GitHub repository URL: ' + name)
        if entry['format'] == 'base64-field':
            field = entry.get('field')
            if not isinstance(field, str) or not re.fullmatch(r'[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)*', field):
                raise ValueError('A base64-field source must name a JSON field: ' + name)
            if not files or not all(k.startswith(path) for k in files):
                raise ValueError('A base64-field source must map files under its path: ' + name)
        if not isinstance(entry.get('update', True), bool):
            raise ValueError('Source update flag must be a boolean: ' + name)
        if entry['destination'] in destinations:
            raise ValueError('Each source needs its own destination: ' + name)
        names.add(name)
        destinations.add(entry['destination'])
    return entries


def checked_destination(root, spec):
    relative = Path(spec['destination'])
    if relative.is_absolute() or '..' in relative.parts:
        raise ValueError('Destination must be inside the repository')
    destination = root / relative
    resolved = destination.resolve()
    if not resolved.is_relative_to(root):
        raise ValueError('Destination escapes the repository')
    if resolved == root or '.git' in relative.parts:
        raise ValueError('Destination must be a dedicated directory inside the repository')
    if resolved != destination:
        raise ValueError('Destination must not contain symbolic links')
    if subprocess.run(['git', '-C', str(root), 'ls-files', '--error-unmatch', '--', str(relative)],
                      capture_output=True).returncode == 0:
        raise ValueError('Destination must not be tracked by git; add it to .gitignore')
    if destination.exists():
        if not destination.is_dir():
            raise ValueError('Destination must be a directory')
        if any(destination.iterdir()):
            provenance = destination / 'SOURCE.json'
            if not provenance.is_file():
                raise ValueError('Destination must be empty or contain a previous snapshot')
            metadata = json.loads(provenance.read_text())
            if metadata.get('repository') != repository(spec) or not isinstance(metadata.get('files'), dict):
                raise ValueError('Destination must contain valid snapshot provenance')
            extra = read_snapshot(destination).keys() - metadata['files'].keys() - {'SOURCE.json'}
            if extra:
                raise ValueError('Destination contains files outside the previous snapshot')
    return destination


def sync_source(root, spec, args):
    """Materializes one pin, or with --update moves it; returns the resulting commit and file count."""
    pin = spec['commit']
    # --ref and --source name a commit and a checkout of ffe-system-test-data. A source in another repository keeps
    # its pin, and a reviewed manifest change moves it. A source with "update": false keeps its pin too.
    default = repository(spec) == REPOSITORY
    update = args.update and default and spec.get('update', True)
    local = args.source if default else None
    destination = checked_destination(root, spec)
    before = read_snapshot(destination)
    current = None
    if 'SOURCE.json' in before:
        metadata = json.loads(before['SOURCE.json'])
        # A snapshot from a different path or file map does not match the pin, so import it again.
        if metadata.get('source') == source_spec(spec):
            current = metadata['commit']
    if args.verify:
        if 'SOURCE.json' in before and current is None:
            raise ValueError(f"Fetched {spec['name']} snapshot was imported with a different source specification; "
                             'run without --verify')
        if current != pin:
            raise ValueError(f"Fetched {spec['name']} snapshot ({current}) does not match the pin ({pin}); "
                             'run without --verify')
        verify(destination, spec)
        return pin, None
    ref = (args.ref or 'main') if update else pin
    if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._/-]*', ref) or '..' in ref:
        raise ValueError('Invalid fixture revision')
    if not update and current == pin:
        verify(destination, spec)
        after = before
    else:
        with tempfile.TemporaryDirectory(prefix='ffe-precompute-') as temporary:
            source = local
            fetched = source is None
            if fetched:
                source = Path(temporary) / 'source'
                subprocess.run(['git', 'init', '-q', str(source)], check=True)
                fetch(source, ref, repository(spec))
                ref = 'FETCH_HEAD'
            after = snapshot(source, ref, spec)
            pinned = None
            if update and json.loads(after['SOURCE.json'])['commit'] != pin:
                # Compare with the cached snapshot only when it verifies; otherwise read the pin from Git.
                if current == pin:
                    try:
                        verify(destination, spec)
                        pinned = before
                    except (ValueError, KeyError, TypeError):
                        pinned = None
                if pinned is None:
                    try:
                        if fetched:
                            fetch(source, pin, repository(spec))
                            pinned = snapshot(source, 'FETCH_HEAD', spec)
                        else:
                            pinned = snapshot(source, pin, spec)
                    except (Exception, SystemExit) as error:  # pylint: disable=broad-except
                        # Moving the pin needs proof that the imported files changed.
                        raise ValueError(f"Cannot read the pinned {spec['name']} snapshot ({pin}); "
                                         'the update stops and keeps the pin') from error
        # An upstream commit that changes no imported file keeps the pin.
        if pinned is not None and json.loads(after['SOURCE.json'])['commit'] != pin \
                and {k: v for k, v in pinned.items() if k != 'SOURCE.json'} == \
                {k: v for k, v in after.items() if k != 'SOURCE.json'}:
            after = pinned
        if before != after:
            write_snapshot(destination, after)
    if spec.get('unityMetadata'):
        unity_metadata(destination)
    commit = json.loads(after['SOURCE.json'])['commit']
    if spec['format'] == 'precomputed-assignments':
        count = len(json.loads(after['index.json']))
    else:
        count = len(after) - 1
    return commit, count


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--update', action='store_true',
                        help='Pin a new upstream revision for each ffe-system-test-data source, then fetch it')
    parser.add_argument('--ref', help='Revision of ffe-system-test-data to pin with --update (default: main)')
    parser.add_argument('--source', type=Path, help='Read a local ffe-system-test-data checkout instead of fetching')
    parser.add_argument('--verify', action='store_true', help='Verify the fetched snapshots against the pins without network access')
    parser.add_argument('--only', metavar='NAME', action='append',
                        help='Sync or verify only the source with this name; repeat it to select more sources')
    args = parser.parse_args()
    if args.ref is not None and not args.update:
        parser.error('--ref requires --update; the default run fetches the pins')
    if args.verify and args.update:
        parser.error('Use either --verify or --update')
    root = Path(__file__).resolve().parent.parent
    config_path = root / 'ci/feature-flags-precomputed-fixtures.json'
    config = json.loads(config_path.read_text())
    changed = []
    summary = []
    counts = []
    selected = sources(config)
    if args.only is not None:
        missing = sorted(set(args.only) - {spec['name'] for spec in selected})
        if missing:
            parser.error('--only names no source: ' + ', '.join(missing))
        selected = [spec for spec in selected if spec['name'] in args.only]
    for spec in selected:
        commit, count = sync_source(root, spec, args)
        if args.verify:
            continue
        if commit != spec['commit']:
            changed.append(spec['name'])
            spec['commit'] = commit
        summary.append(f"{spec['name']}@{commit}")
        counts.append(count)
        print(f"Feature flags fixtures ({spec['name']}): {commit}; {count} files; "
              f"pin changed={str(spec['name'] in changed).lower()}")
    if args.verify:
        return
    if changed:
        config_path.write_text(json.dumps(config, indent=2) + '\n')
    if os.environ.get('GITHUB_OUTPUT'):
        with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
            output.write(f"changed={str(bool(changed)).lower()}\nsource_commit={', '.join(summary)}\n"
                         f"fixture_count={sum(counts)}\n")

if __name__ == '__main__':
    main()

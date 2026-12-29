#!/usr/bin/env python3
# Unless explicitly stated otherwise, all files in this repository are licensed under the
# Apache License Version 2.0. This product includes software developed at Datadog
# (https://www.datadoghq.com/). Copyright 2025-Present Datadog, Inc.
"""Tests for sync-feature-flags-precomputed-fixtures.py. Run: python3 ci/test-sync-feature-flags-precomputed-fixtures.py"""
import argparse
import base64
import importlib.util
import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

_SPEC = importlib.util.spec_from_file_location(
    'sync_fixtures', Path(__file__).resolve().parent / 'sync-feature-flags-precomputed-fixtures.py')
sync = importlib.util.module_from_spec(_SPEC)
_SPEC.loader.exec_module(sync)


OTHER_REPOSITORY = 'https://github.com/DataDog/openfeature-js-client.git'
RULES = b'\x0a\x02ok'


def _browser_spec(**fields):
    return dict({'name': 'browser', 'repository': OTHER_REPOSITORY, 'format': 'base64-field',
                 'path': 'packages/browser/test/data/',
                 'files': {'packages/browser/test/data/rules-v1-wire.json': 'rules.binpb'},
                 'field': 'rules.response'}, **fields)


def _commit_all(root):
    subprocess.run(['git', 'init', '-q', str(root)], check=True)
    subprocess.run(['git', '-C', str(root), 'add', '-A'], check=True)
    subprocess.run(['git', '-C', str(root), '-c', 'user.name=t', '-c', 'user.email=t@t', 'commit', '-qm', 'c'],
                   check=True)


def _rev_parse(root):
    return subprocess.run(['git', '-C', str(root), 'rev-parse', 'HEAD'],
                          check=True, capture_output=True, text=True).stdout.strip()


def _other_upstream(root, response=base64.b64encode(RULES).decode()):
    """A repository like openfeature-js-client, with a rules fixture that holds a base64 response."""
    target = root / 'packages/browser/test/data/rules-v1-wire.json'
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(json.dumps({'version': 1, 'rules': {'etag': 'e', 'response': response}}))
    _commit_all(root)


def _upstream(root):
    def write(path, text):
        target = root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text)
    for path in sync.PRECOMPUTED['files']:
        write(path, path)
    write('precomputed-assignments/cases/a.json', json.dumps({'name': 'a', 'evaluations': [], 'response': {'n': 5.0}}))
    write('response-signing/v1/corpus.json', '{"cases": []}')
    write('response-signing/v1/nested/case.json', '{}')
    write('response-signing/v1/generate.sh', '#!/bin/sh\n')
    (root / 'response-signing/v1/generate.sh').chmod(0o755)
    _commit_all(root)


class SnapshotTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        root = Path(self.temporary.name)
        _upstream(root / 'upstream')
        self.destination = root / 'precomputed'
        sync.write_snapshot(self.destination, sync.snapshot(root / 'upstream', 'HEAD'))
        self.tree = root / 'tree'
        self.tree_spec = {'name': 'tree', 'format': 'tree', 'path': 'response-signing/v1/'}
        sync.write_snapshot(self.tree, sync.snapshot(root / 'upstream', 'HEAD', self.tree_spec))

    def tearDown(self):
        self.temporary.cleanup()

    def test_verify_ignores_finder_metadata(self):
        (self.destination / '.DS_Store').write_bytes(b'\0')
        (self.destination / 'cases' / '.DS_Store').write_bytes(b'\0')
        self.assertNotIn('.DS_Store', sync.read_snapshot(self.destination))
        sync.verify(self.destination)

    def test_verify_rejects_stray_file(self):
        (self.destination / 'cases' / 'stray.json').write_text('{}')
        with self.assertRaises(ValueError):
            sync.verify(self.destination)

    def test_tree_source_copies_every_file_under_its_path(self):
        self.assertEqual(sorted(sync.read_snapshot(self.tree)),
                         ['SOURCE.json', 'corpus.json', 'generate.sh', 'nested/case.json'])
        sync.verify(self.tree, self.tree_spec)

    def test_tree_source_keeps_explicit_file_mapping(self):
        spec = dict(self.tree_spec, files={'response-signing/v1/corpus.json': 'renamed.json'})
        snapshot = sync.snapshot(Path(self.temporary.name) / 'upstream', 'HEAD', spec)
        self.assertEqual(sorted(snapshot), ['SOURCE.json', 'generate.sh', 'nested/case.json', 'renamed.json'])

    def test_tree_source_rejects_symbolic_links(self):
        upstream = Path(self.temporary.name) / 'upstream'
        (upstream / 'response-signing/v1/link.json').symlink_to('corpus.json')
        subprocess.run(['git', '-C', str(upstream), 'add', '-A'], check=True)
        subprocess.run(['git', '-C', str(upstream), '-c', 'user.name=t', '-c', 'user.email=t@t', 'commit', '-qm', 'l'],
                       check=True)
        with self.assertRaises(ValueError):
            sync.snapshot(upstream, 'HEAD', self.tree_spec)

    def test_response_preserves_numeric_tokens(self):
        self.assertEqual((self.destination / 'responses/cases/a.json').read_text(), '{"n": 5.0}\n')

    def test_ffe_system_test_data_sources_keep_their_provenance(self):
        provenance = json.loads((self.tree / 'SOURCE.json').read_text())
        self.assertEqual(provenance['repository'], sync.REPOSITORY)
        self.assertEqual(provenance['source'], {'format': 'tree', 'path': 'response-signing/v1/', 'files': {}})

    def test_base64_field_source_writes_the_bytes_of_one_field(self):
        other = Path(self.temporary.name) / 'other'
        _other_upstream(other)
        destination = Path(self.temporary.name) / 'browser'
        sync.write_snapshot(destination, sync.snapshot(other, 'HEAD', _browser_spec()))
        self.assertEqual(sorted(sync.read_snapshot(destination)), ['SOURCE.json', 'rules.binpb'])
        self.assertEqual((destination / 'rules.binpb').read_bytes(), RULES)
        provenance = json.loads((destination / 'SOURCE.json').read_text())
        self.assertEqual(provenance['repository'], OTHER_REPOSITORY)
        self.assertEqual(provenance['commit'], _rev_parse(other))
        self.assertEqual(provenance['source']['field'], 'rules.response')
        sync.verify(destination, _browser_spec())
        for spec in (_browser_spec(field='rules.etag'), _browser_spec(repository=sync.REPOSITORY)):
            with self.assertRaises(ValueError):
                sync.verify(destination, spec)

    def test_base64_field_source_rejects_a_missing_or_invalid_field(self):
        other = Path(self.temporary.name) / 'other'
        _other_upstream(other, response='not base64!')
        for spec in (_browser_spec(), _browser_spec(field='rules.missing'), _browser_spec(field='version')):
            with self.assertRaises((ValueError, TypeError)):
                sync.snapshot(other, 'HEAD', spec)


class FetchTest(unittest.TestCase):
    def test_retries_with_timeout_then_succeeds(self):
        calls = []

        def run(*args, **kwargs):
            calls.append(kwargs)
            if len(calls) == 1:
                raise subprocess.TimeoutExpired(args[0], kwargs['timeout'])
            if len(calls) == 2:
                raise subprocess.CalledProcessError(128, args[0])

        with mock.patch.object(sync.subprocess, 'run', side_effect=run), mock.patch.object(sync.time, 'sleep'):
            sync.fetch(Path('source'), 'main')
        self.assertEqual(len(calls), 3)
        self.assertTrue(all(call['timeout'] == sync.FETCH_TIMEOUT_SECONDS for call in calls))

    def test_fetches_the_given_repository(self):
        with mock.patch.object(sync.subprocess, 'run') as run:
            sync.fetch(Path('source'), 'main', OTHER_REPOSITORY)
        self.assertIn(OTHER_REPOSITORY, run.call_args.args[0])

    def test_fails_after_last_attempt(self):
        error = subprocess.CalledProcessError(128, ['git'])
        with mock.patch.object(sync.subprocess, 'run', side_effect=error) as run, \
                mock.patch.object(sync.time, 'sleep'):
            with self.assertRaises(subprocess.CalledProcessError):
                sync.fetch(Path('source'), 'main')
        self.assertEqual(run.call_count, sync.FETCH_ATTEMPTS)



class UpdateTest(unittest.TestCase):
    """Runs the script in a temporary consumer repository against a local upstream checkout."""

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        root = Path(self.temporary.name)
        self.upstream = root / 'upstream'
        _upstream(self.upstream)
        self.consumer = root / 'consumer'
        (self.consumer / 'ci').mkdir(parents=True)
        script = Path(_SPEC.origin).read_text()
        (self.consumer / 'ci' / 'sync.py').write_text(script)
        self.config = self.consumer / 'ci' / 'feature-flags-precomputed-fixtures.json'
        self.config.write_text(json.dumps({'sources': [
            dict(sync.PRECOMPUTED, destination='fixtures', commit=self._head()),
            {'name': 'signing', 'format': 'tree', 'path': 'response-signing/v1/', 'destination': 'signing',
             'commit': self._head()},
        ]}))
        subprocess.run(['git', 'init', '-q', str(self.consumer)], check=True)

    def tearDown(self):
        self.temporary.cleanup()

    def _head(self):
        return subprocess.run(['git', '-C', str(self.upstream), 'rev-parse', 'HEAD'],
                              check=True, capture_output=True, text=True).stdout.strip()

    def _commit(self, path, text):
        (self.upstream / path).parent.mkdir(parents=True, exist_ok=True)
        (self.upstream / path).write_text(text)
        subprocess.run(['git', '-C', str(self.upstream), 'add', '-A'], check=True)
        subprocess.run(['git', '-C', str(self.upstream), '-c', 'user.name=t', '-c', 'user.email=t@t',
                        'commit', '-qm', path], check=True)
        return self._head()

    def _run(self, *args):
        return subprocess.run(['python3', str(self.consumer / 'ci' / 'sync.py'), *args], capture_output=True, text=True)

    def _update(self, ref, source=0):
        self._run('--update', '--ref', ref, '--source', str(self.upstream)).check_returncode()
        return json.loads(self.config.read_text())['sources'][source]['commit']

    def test_update_keeps_the_pin_when_no_imported_file_changed(self):
        pinned = self._head()
        unrelated = self._commit('unrelated/notes.md', 'notes')
        self.assertNotEqual(unrelated, pinned)
        self.assertEqual(self._update(unrelated), pinned)
        # A fresh checkout has no local snapshot to compare.
        subprocess.run(['rm', '-rf', str(self.consumer / 'fixtures')], check=True)
        self.assertEqual(self._update(unrelated), pinned)
        changed = self._commit('precomputed-assignments/cases/b.json',
                               json.dumps({'name': 'b', 'evaluations': [], 'response': {}}))
        self.assertEqual(self._update(changed), changed)

    def test_update_keeps_the_pin_when_the_cached_snapshot_is_incomplete(self):
        pinned = self._head()
        self._update(pinned)
        (self.consumer / 'fixtures' / 'cases' / 'a.json').unlink()
        unrelated = self._commit('unrelated/notes.md', 'notes')
        self.assertEqual(self._update(unrelated), pinned)
        self.assertTrue((self.consumer / 'fixtures' / 'cases' / 'a.json').is_file())

    def test_update_stops_when_the_old_pin_is_unreadable(self):
        config = json.loads(self.config.read_text())
        config['sources'][0]['commit'] = 'f' * 40
        self.config.write_text(json.dumps(config))
        unrelated = self._commit('unrelated/notes.md', 'notes')
        result = self._run('--update', '--ref', unrelated, '--source', str(self.upstream))
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('pinned', result.stderr)
        self.assertEqual(json.loads(self.config.read_text())['sources'][0]['commit'], 'f' * 40)

    def test_update_moves_each_pin_independently(self):
        pinned = self._head()
        changed = self._commit('response-signing/v1/corpus.json', '{"cases": [1]}')
        self.assertEqual(self._update(changed, source=1), changed)
        self.assertEqual(json.loads(self.config.read_text())['sources'][0]['commit'], pinned)
        self.assertEqual((self.consumer / 'signing' / 'nested' / 'case.json').read_text(), '{}')
        self.assertEqual(json.loads((self.consumer / 'signing' / 'SOURCE.json').read_text())['commit'], changed)

    def test_update_keeps_a_source_without_updates(self):
        pinned = self._head()
        config = json.loads(self.config.read_text())
        config['sources'][1]['update'] = False
        self.config.write_text(json.dumps(config))
        self._commit('response-signing/v1/corpus.json', '{"cases": [1]}')
        changed = self._commit('precomputed-assignments/cases/b.json',
                               json.dumps({'name': 'b', 'evaluations': [], 'response': {}}))
        self.assertEqual(self._update(changed), changed)
        self.assertEqual(json.loads(self.config.read_text())['sources'][1]['commit'], pinned)
        self.assertFalse(json.loads(self.config.read_text())['sources'][1]['update'])
        self.assertEqual(json.loads((self.consumer / 'signing' / 'SOURCE.json').read_text())['commit'], pinned)

    def test_verify_checks_each_source(self):
        self._update(self._head())
        self.assertEqual(self._run('--verify').returncode, 0)
        (self.consumer / 'signing' / 'corpus.json').write_text('changed')
        result = self._run('--verify')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('checksums', result.stderr)

    def test_changed_source_specification_imports_again(self):
        self._update(self._head())
        config = json.loads(self.config.read_text())
        config['sources'][1]['path'] = 'response-signing/v1/nested/'
        self.config.write_text(json.dumps(config))
        result = self._run('--verify')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('source specification', result.stderr)
        self._run('--source', str(self.upstream)).check_returncode()
        self.assertEqual(sorted(sync.read_snapshot(self.consumer / 'signing')), ['SOURCE.json', 'case.json'])
        self.assertEqual(self._run('--verify').returncode, 0)

    def test_update_keeps_the_pin_of_a_source_in_another_repository(self):
        other = Path(self.temporary.name) / 'other'
        _other_upstream(other)
        spec = _browser_spec(destination='browser', commit=_rev_parse(other))
        # The snapshot matches the pin, so the runs below do not fetch it: --source reads ffe-system-test-data only.
        sync.write_snapshot(self.consumer / 'browser', sync.snapshot(other, 'HEAD', spec))
        config = json.loads(self.config.read_text())
        config['sources'].append(spec)
        self.config.write_text(json.dumps(config))
        changed = self._commit('response-signing/v1/corpus.json', '{"cases": [1]}')
        self.assertEqual(self._update(changed, source=1), changed)
        self.assertEqual(json.loads(self.config.read_text())['sources'][2]['commit'], spec['commit'])
        self.assertEqual((self.consumer / 'browser' / 'rules.binpb').read_bytes(), RULES)
        self.assertEqual(self._run('--verify').returncode, 0)

    def test_fetches_a_source_in_another_repository_at_its_pin(self):
        other = Path(self.temporary.name) / 'other'
        _other_upstream(other)
        spec = _browser_spec(destination='browser', commit=_rev_parse(other))
        calls = []

        def fetch(source, ref, url=sync.REPOSITORY):
            calls.append((ref, url))
            subprocess.run(['git', '-C', str(source), 'fetch', '-q', str(other), 'HEAD'], check=True)

        # --update, --ref and --source name ffe-system-test-data, so they do not apply to this source.
        args = argparse.Namespace(update=True, ref='main', source=self.upstream, verify=False)
        with mock.patch.object(sync, 'fetch', side_effect=fetch):
            result = sync.sync_source(self.consumer.resolve(), spec, args)
        self.assertEqual(calls, [(spec['commit'], OTHER_REPOSITORY)])
        self.assertEqual(result, (spec['commit'], 1))
        self.assertEqual((self.consumer / 'browser' / 'rules.binpb').read_bytes(), RULES)

    def test_only_syncs_the_named_source(self):
        self._run('--only', 'signing', '--source', str(self.upstream)).check_returncode()
        self.assertTrue((self.consumer / 'signing' / 'SOURCE.json').is_file())
        self.assertFalse((self.consumer / 'fixtures').exists())
        self.assertEqual(self._run('--only', 'signing', '--verify').returncode, 0)
        result = self._run('--only', 'missing', '--verify')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('names no source', result.stderr)

    def test_only_repeats_to_sync_several_sources(self):
        self._run('--only', 'signing', '--only', sync.PRECOMPUTED['name'], '--source', str(self.upstream)).check_returncode()
        self.assertTrue((self.consumer / 'signing' / 'SOURCE.json').is_file())
        self.assertTrue((self.consumer / 'fixtures' / 'SOURCE.json').is_file())
        result = self._run('--only', 'signing', '--only', 'missing', '--verify')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('names no source: missing', result.stderr)

    def test_rejects_invalid_manifest(self):
        for sources in ([], [{'name': 'x', 'format': 'zip', 'path': 'x/', 'destination': 'x', 'commit': '0' * 40}],
                        [dict(sync.PRECOMPUTED, destination='same', commit='0' * 40),
                         {'name': 'other', 'format': 'tree', 'path': 'x/', 'destination': 'same', 'commit': '0' * 40}],
                        [dict(sync.PRECOMPUTED, destination='x', commit='0' * 40, update='no')]):
            self.config.write_text(json.dumps({'sources': sources}))
            self.assertNotEqual(self._run('--verify').returncode, 0)

    def test_rejects_an_invalid_repository_or_base64_field(self):
        browser = _browser_spec(destination='x', commit='0' * 40)
        for source, error in ((dict(browser, repository='https://example.com/DataDog/x.git'), 'repository'),
                              (dict(browser, repository='file:///tmp/x.git'), 'repository'),
                              (dict(browser, field=''), 'JSON field'),
                              ({k: v for k, v in browser.items() if k != 'field'}, 'JSON field'),
                              (dict(browser, files={'other/rules-v1-wire.json': 'rules.binpb'}), 'under its path')):
            self.config.write_text(json.dumps({'sources': [source]}))
            result = self._run('--verify')
            self.assertNotEqual(result.returncode, 0)
            self.assertIn(error, result.stderr)

if __name__ == '__main__':
    unittest.main()

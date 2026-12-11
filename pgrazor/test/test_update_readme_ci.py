import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools'))
import update_readme_ci


SAMPLE_EMPTY = """# Repo

## Latest CI builds

| Branch | Commit | Last feature | Result | Run time | Download |
| --- | --- | --- | --- | --- | --- |

## Repository layout
"""


class UpdateReadmeCiTests(unittest.TestCase):
    def test_inserts_into_empty_table_and_preserves_surrounding_sections(self):
        updated = update_readme_ci.update_readme_text(
            SAMPLE_EMPTY,
            branch='main',
            sha='b17b419abcdef',
            run_url='https://github.com/7sarus/PGRazor/actions/runs/12345',
            feature='feat: add thing',
            conclusion='success',
        )
        expected_row = '| `main` | [`b17b419a`](https://github.com/7sarus/PGRazor/actions/runs/12345) | feat: add thing | ✅ Success |  | — |'
        self.assertIn(expected_row, updated)
        self.assertTrue(updated.endswith('\n## Repository layout\n'))

        with_download = update_readme_ci.update_readme_text(
            SAMPLE_EMPTY,
            branch='pr/test',
            sha='c28c520fedcba',
            run_url='https://github.com/7sarus/PGRazor/actions/runs/12346',
            feature='feat: build android',
            conclusion='success',
            download_url='https://github.com/7sarus/PGRazor/actions/runs/12346/artifacts/67890',
        )
        self.assertIn(
            '| `pr/test` | [`c28c520f`](https://github.com/7sarus/PGRazor/actions/runs/12346) | feat: build android | ✅ Success |  | [PGRazor-android](https://github.com/7sarus/PGRazor/actions/runs/12346/artifacts/67890) |',
            with_download,
        )

    def test_prepends_enforces_limit_and_deduplicates_run_url(self):
        text = SAMPLE_EMPTY
        for i in range(1, 10):
            text = update_readme_ci.update_readme_text(
                text,
                branch='main',
                sha=f'{i:08x}',
                run_url=f'https://github.com/7sarus/PGRazor/actions/runs/{i}',
                feature=f'commit {i}',
                conclusion='failure' if i == 9 else 'success',
                limit=8,
            )
        rows = [line for line in text.splitlines() if line.startswith('| `')]
        self.assertEqual(len(rows), 8)
        self.assertIn('/runs/9)', rows[0])
        self.assertIn('❌ Failure', rows[0])
        self.assertIn('/runs/2)', rows[-1])

        # Re-running the same run_url updates it in place at the top without duplicating.
        text = update_readme_ci.update_readme_text(
            text,
            branch='main',
            sha='00000009',
            run_url='https://github.com/7sarus/PGRazor/actions/runs/9',
            feature='commit 9',
            conclusion='success',
            limit=8,
        )
        rows = [line for line in text.splitlines() if line.startswith('| `')]
        self.assertEqual(len(rows), 8)
        self.assertEqual(sum('/runs/9)' in r for r in rows), 1)
        self.assertIn('✅ Success', rows[0])

    def test_ugly_inputs_and_error_paths(self):
        updated = update_readme_ci.update_readme_text(
            SAMPLE_EMPTY,
            branch='feature/`test`|1',
            sha='ABCDEF123456',
            run_url='https://github.com/7sarus/PGRazor/actions/runs/77',
            feature='\n\tfix: handle a | b\r\n\nbody details ignored\n',
            conclusion='timed_out',
        )
        self.assertIn(
            '| `feature/test/1` | [`abcdef12`](https://github.com/7sarus/PGRazor/actions/runs/77) | fix: handle a \\| b | ❌ Failure |  | — |',
            updated,
        )

        # Skipped runs leave README untouched.
        self.assertEqual(
            update_readme_ci.update_readme_text(
                SAMPLE_EMPTY,
                branch='main',
                sha='1234567',
                run_url='https://github.com/7sarus/PGRazor/actions/runs/78',
                feature='ignored',
                conclusion='skipped',
            ),
            SAMPLE_EMPTY,
        )

        for kwargs in (
            {'branch': 'main', 'sha': 'bad', 'run_url': 'https://github.com/a/b/actions/runs/1', 'feature': 'x', 'conclusion': 'success'},
            {'branch': 'main', 'sha': '1234567', 'run_url': 'http://insecure', 'feature': 'x', 'conclusion': 'success'},
            {'branch': 'main', 'sha': '1234567', 'run_url': 'https://github.com/a/b/actions/runs/1', 'feature': 'x', 'conclusion': 'bogus'},
            {'branch': 'main', 'sha': '1234567', 'run_url': 'https://github.com/a/b/actions/runs/1', 'feature': 'x', 'conclusion': 'success', 'download_url': 'https://github.com/a/b/releases/download/v1/PGRazor-Root.apk'},
            {'branch': 'main', 'sha': '1234567', 'run_url': 'https://github.com/a/b/actions/runs/1', 'feature': 'x', 'conclusion': 'success', 'download_url': 'http://github.com/a/b/actions/runs/1/artifacts/2'},
            {'branch': 'main', 'sha': '1234567', 'run_url': 'https://github.com/a/b/actions/runs/1', 'feature': 'x', 'conclusion': 'success', 'download_url': 'https://github.com/a/b/actions/runs/1/artifacts/2|bad'},
        ):
            with self.assertRaises(ValueError):
                update_readme_ci.update_readme_text(SAMPLE_EMPTY, **kwargs)

        with self.assertRaises(ValueError):
            update_readme_ci.update_readme_text(
                '# No CI table here\n',
                branch='main',
                sha='1234567',
                run_url='https://github.com/a/b/actions/runs/1',
                feature='x',
                conclusion='success',
            )

    def test_fetch_run_artifacts_and_runs_in_main(self):
        self.assertEqual(
            update_readme_ci.fetch_run_artifacts(
                '7sarus/PGRazor',
                'https://github.com/7sarus/PGRazor/actions/runs/777',
                token='',
            ),
            [],
        )
        self.assertEqual(
            update_readme_ci.fetch_android_artifact_url(
                '7sarus/PGRazor',
                'https://github.com/7sarus/PGRazor/actions/runs/777',
                token='',
            ),
            '',
        )

        payload = {
            'artifacts': [
                {'id': 11, 'name': 'PGRazor-source-tools', 'expired': False},
                {'id': 22, 'name': 'PGRazor-android', 'expired': True},
                {'id': 42, 'name': 'PGRazor-android', 'expired': False},
            ],
        }
        with mock.patch.object(update_readme_ci, '_github_get_json', return_value=payload) as getter:
            self.assertEqual(
                update_readme_ci.fetch_run_artifacts(
                    '7sarus/PGRazor',
                    'https://github.com/7sarus/PGRazor/actions/runs/777',
                    token='tok',
                ),
                [
                    ('PGRazor-android', 'https://github.com/7sarus/PGRazor/actions/runs/777/artifacts/42'),
                    ('PGRazor-source-tools', 'https://github.com/7sarus/PGRazor/actions/runs/777/artifacts/11'),
                ],
            )
            self.assertEqual(
                update_readme_ci.fetch_android_artifact_url(
                    '7sarus/PGRazor',
                    'https://github.com/7sarus/PGRazor/actions/runs/777',
                    token='tok',
                ),
                'https://github.com/7sarus/PGRazor/actions/runs/777/artifacts/42',
            )
            getter.assert_called_with(
                'https://api.github.com/repos/7sarus/PGRazor/actions/runs/777/artifacts?per_page=100',
                'tok',
            )

        with mock.patch.object(
            update_readme_ci,
            '_github_get_json',
            return_value={'artifacts': [{'id': 11, 'name': 'PGRazor-source-tools', 'expired': False}]},
        ):
            self.assertEqual(
                update_readme_ci.fetch_run_artifacts(
                    '7sarus/PGRazor',
                    'https://github.com/7sarus/PGRazor/actions/runs/777',
                    token='tok',
                ),
                [('PGRazor-source-tools', 'https://github.com/7sarus/PGRazor/actions/runs/777/artifacts/11')],
            )

        root_bundle_payload = {
            'artifacts': [
                {'id': 51, 'name': 'PGRazor-Root-module.zip', 'expired': False},
                {'id': 52, 'name': 'PGRazor-Root.apk', 'expired': False},
                {'id': 53, 'name': 'bad[name]|1\n', 'expired': False},
                {'id': 54, 'name': '   ', 'expired': False},
                {'id': True, 'name': 'ignored', 'expired': False},
            ],
        }
        with mock.patch.object(update_readme_ci, '_github_get_json', return_value=root_bundle_payload):
            self.assertEqual(
                update_readme_ci.format_download(
                    update_readme_ci.fetch_run_artifacts(
                        '7sarus/PGRazor',
                        'https://github.com/7sarus/PGRazor/actions/runs/888',
                        token='tok',
                    )
                ),
                '[PGRazor-Root-module.zip](https://github.com/7sarus/PGRazor/actions/runs/888/artifacts/51), '
                '[PGRazor-Root.apk](https://github.com/7sarus/PGRazor/actions/runs/888/artifacts/52), '
                '[bad(name)\\|1](https://github.com/7sarus/PGRazor/actions/runs/888/artifacts/53)',
            )

        with self.assertRaises(ValueError):
            update_readme_ci.format_download([('', 'https://github.com/a/b/actions/runs/1/artifacts/2')])
        with self.assertRaises(ValueError):
            update_readme_ci.format_download([(None, 'https://github.com/a/b/actions/runs/1/artifacts/2')])

        with tempfile.TemporaryDirectory() as tmp:
            copy = Path(tmp) / 'README.md'
            copy.write_text(SAMPLE_EMPTY, encoding='utf-8')
            env = {'GITHUB_REPOSITORY': '7sarus/PGRazor', 'GITHUB_TOKEN': 'tok', 'CI_DOWNLOAD_URL': ''}
            with mock.patch.dict(os.environ, env), mock.patch.object(update_readme_ci, '_github_get_json', return_value=payload) as getter:
                self.assertEqual(update_readme_ci.main([
                    '--readme', str(copy),
                    '--branch', 'main',
                    '--sha', '12345678',
                    '--run-url', 'https://github.com/7sarus/PGRazor/actions/runs/777',
                    '--feature', 'feat: android ci artifact',
                    '--conclusion', 'success',
                ]), 0)
                getter.assert_called_once()
                self.assertEqual(update_readme_ci.main([
                    '--readme', str(copy),
                    '--branch', 'main',
                    '--sha', '87654321',
                    '--run-url', 'https://github.com/7sarus/PGRazor/actions/runs/778',
                    '--feature', 'feat: failed build',
                    '--conclusion', 'failure',
                ]), 0)
                getter.assert_called_once()
            rows = [line for line in copy.read_text(encoding='utf-8').splitlines() if line.startswith('| `')]
            self.assertIn('| — |', rows[0])
            self.assertIn(
                '[PGRazor-android](https://github.com/7sarus/PGRazor/actions/runs/777/artifacts/42), '
                '[PGRazor-source-tools](https://github.com/7sarus/PGRazor/actions/runs/777/artifacts/11)',
                rows[1],
            )

    def test_updates_copy_of_real_readme(self):
        readme_text = (ROOT / 'README.md').read_text(encoding='utf-8')
        with tempfile.TemporaryDirectory() as tmp:
            copy = Path(tmp) / 'README.md'
            copy.write_text(readme_text, encoding='utf-8')
            with mock.patch.dict(os.environ, {'GITHUB_TOKEN': '', 'CI_DOWNLOAD_URL': ''}):
                exit_code = update_readme_ci.main([
                    '--readme', str(copy),
                    '--branch', 'main',
                    '--sha', 'b17b419012345678',
                    '--run-url', 'https://github.com/7sarus/PGRazor/actions/runs/99999999',
                    '--feature', 'merge: upstream v0.3.10 with local features',
                    '--conclusion', 'success',
                ])
            self.assertEqual(exit_code, 0)
            lines = copy.read_text(encoding='utf-8').splitlines()
            table_rows = [line for line in lines if line.startswith('| `')]
            self.assertEqual(len(table_rows), 8)
            self.assertTrue(table_rows[0].endswith('| — |'))
            self.assertTrue(table_rows[0].startswith('| `main` | [`b17b4190`](https://github.com/7sarus/PGRazor/actions/runs/99999999) |'))


if __name__ == '__main__':
    unittest.main()

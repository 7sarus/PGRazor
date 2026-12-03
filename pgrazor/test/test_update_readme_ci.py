from pathlib import Path
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools'))
import update_readme_ci


SAMPLE_EMPTY = """# Repo

## Latest CI builds

| Branch | Commit | Last feature | Result | Run time |
| --- | --- | --- | --- | --- |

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
        expected_row = '| `main` | [`b17b419a`](https://github.com/7sarus/PGRazor/actions/runs/12345) | feat: add thing | ✅ Success |  |'
        self.assertIn(expected_row, updated)
        self.assertTrue(updated.endswith('\n## Repository layout\n'))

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
            '| `feature/test/1` | [`abcdef12`](https://github.com/7sarus/PGRazor/actions/runs/77) | fix: handle a \\| b | ❌ Failure |  |',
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

    def test_updates_copy_of_real_readme(self):
        readme_text = (ROOT / 'README.md').read_text(encoding='utf-8')
        with tempfile.TemporaryDirectory() as tmp:
            copy = Path(tmp) / 'README.md'
            copy.write_text(readme_text, encoding='utf-8')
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
            self.assertTrue(table_rows[0].startswith('| `main` | [`b17b4190`](https://github.com/7sarus/PGRazor/actions/runs/99999999) |'))


if __name__ == '__main__':
    unittest.main()

"""Exercise the root installer's bounded su-shell on a plain JVM, offline.

RootShell has no Android dependency, so its output-drain / timeout logic runs as a
host-JVM fixture with fake Processes (no su, no root manager, no device). This guards
the timeout fix: a command whose output stream stays open after su is killed must not
pin the caller. No credentials, device, or network are used.
"""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import unittest

from test_control_java import java_tools

ROOT = Path(__file__).resolve().parents[1]


class RootedInstallerShellTests(unittest.TestCase):
    def test_bounded_shell(self):
        compiler, runtime = java_tools()
        sources = [
            ROOT / 'root-installer/src/dev/pgrazor/root/RootShell.java',
            ROOT / 'root-installer/test/RootShellTest.java',
        ]
        with tempfile.TemporaryDirectory(prefix='pgrazor-rootshell-') as work:
            compiled = subprocess.run(
                [str(compiler), '-encoding', 'UTF-8', '-d', work, *map(str, sources)],
                capture_output=True, text=True, timeout=30)
            self.assertEqual(compiled.returncode, 0, compiled.stdout + compiled.stderr)
            tested = subprocess.run(
                [str(runtime), '-cp', work, 'dev.pgrazor.root.RootShellTest'],
                capture_output=True, text=True, timeout=30)
            self.assertEqual(tested.returncode, 0, tested.stdout + tested.stderr)
            self.assertIn('PASS root shell', tested.stdout)

    def test_toggle_state_and_executable_commands(self):
        compiler, runtime = java_tools()
        bash = shutil.which('bash')
        if os.name == 'nt':
            candidate = Path(os.environ.get('ProgramFiles', 'C:/Program Files')) / 'Git/bin/bash.exe'
            if candidate.exists(): bash = str(candidate)
        with tempfile.TemporaryDirectory(prefix='pgrazor-root-toggle-') as work:
            base = ROOT / 'root-installer'
            sources = [base / 'src/dev/pgrazor/root/RootModuleState.java',
                       base / 'src/dev/pgrazor/root/RootToggleCommand.java', base / 'test/RootToggleTest.java']
            compiled = subprocess.run([str(compiler), '-encoding', 'UTF-8', '-d', work, *map(str,sources)],
                                      capture_output=True, text=True, timeout=30)
            self.assertEqual(compiled.returncode,0,compiled.stderr)
            def java(*args):
                return subprocess.run([str(runtime),'-cp',work,'dev.pgrazor.root.RootToggleTest',*args],
                                      capture_output=True,text=True,timeout=10)
            checked = java()
            self.assertEqual(checked.returncode,0,checked.stderr)
            if not bash: self.skipTest('JVM state passed; POSIX shell unavailable')
            commands = {name: java(name).stdout for name in ('on','off','preserve','rearm','probe')}
            commands['launch'] = java('launch', 'com.nianticlabs.pokemongo/com.nianticlabs.pokemongo.MainActivity').stdout
            folder = Path(work)
            live = folder / 'live'; pending = folder / 'pending'
            (live/'pgrazor').mkdir(parents=True)
            (live/'module.prop').write_text('version=v0.2.5-test\n')
            marker = live/'pgrazor/toggle-v1'; flag = live/'pgrazor/injection-off'
            stopped = folder/'stopped'
            started_with_off = folder/'started_with_off'
            def run(name, fail_stop=False, fail_start=False, soft_error=False):
                script = commands[name].replace('/data/adb/modules_update/pgrazor','./pending').replace('/data/adb/modules/pgrazor','./live')
                if fail_stop:
                    am_fn = 'am(){ return 1; }; '
                else:
                    start_body = (
                        'if [ -e ./live/pgrazor/injection-off ]; then touch started_with_off; fi; '
                        + ('echo "Error: Activity class missing"; return 0; ' if soft_error
                           else ('echo "launch failed"; return 1; ' if fail_start
                                 else 'echo "Status: ok"; return 0; '))
                    )
                    am_fn = (
                        'am(){ if [ "$1" = force-stop ] && [ "$2" = com.nianticlabs.pokemongo ]; then touch stopped; '
                        'elif [ "$1" = start ]; then ' + start_body + 'fi; }; '
                    )
                return subprocess.run([bash,'-c',am_fn+script],cwd=work,capture_output=True,text=True,timeout=10)
            self.assertNotIn('MODTOGGLE=1',run('probe').stdout)
            self.assertNotEqual(run('off').returncode,0)
            self.assertFalse(flag.exists()); self.assertFalse(stopped.exists())
            marker.touch()
            for staged in (False,True):
                if staged: (pending/'pgrazor').mkdir(parents=True)
                for on in (False,True):
                    result=run('on' if on else 'off')
                    self.assertEqual(result.returncode,0,result.stdout+result.stderr)
                    self.assertEqual(flag.is_file(),not on)
                    if staged: self.assertEqual((pending/'pgrazor/injection-off').is_file(),not on)
                    self.assertTrue(stopped.is_file()); stopped.unlink()
                    probe=run('probe').stdout
                    self.assertIn('MODTOGGLE=1',probe)
                    self.assertEqual('MODOFF=1' in probe,not on)
                    self.assertEqual('MODPENDING=1' in probe,staged)
            for block in ('disable','remove'):
                (live/block).touch(); self.assertNotEqual(run('off').returncode,0)
                self.assertFalse(flag.exists()); self.assertFalse(stopped.exists()); (live/block).unlink()
            result=run('off',True)
            self.assertNotEqual(result.returncode,0); self.assertNotIn('PGRAZOR_TOGGLE_OK',result.stdout)
            self.assertTrue(flag.exists())
            run('on'); stopped.unlink()
            (pending/'pgrazor/injection-off').mkdir()
            failed=run('off')
            self.assertNotEqual(failed.returncode,0); self.assertFalse(stopped.exists())
            self.assertNotIn('PGRAZOR_TOGGLE_OK',failed.stdout)
            (pending/'pgrazor/injection-off').rmdir()
            self.assertEqual(run('preserve').returncode,0)
            self.assertTrue((pending/'pgrazor/injection-off').is_file())
            self.assertFalse(stopped.exists())
            # One-shot DEX launch clears injection-off during am start, then restores it even if am fails.
            flag.touch(); (pending/'pgrazor/injection-off').touch()
            launched = run('launch')
            self.assertEqual(launched.returncode,0,launched.stdout+launched.stderr)
            self.assertIn('PGRAZOR_LAUNCH_OK=1',launched.stdout)
            self.assertTrue(stopped.is_file()); stopped.unlink()
            self.assertFalse(started_with_off.exists())
            self.assertTrue(flag.is_file())
            self.assertTrue((pending/'pgrazor/injection-off').is_file())
            for err_kw in ({'fail_start': True}, {'soft_error': True}):
                flag.unlink(); (pending/'pgrazor/injection-off').unlink()
                bad = run('launch', **err_kw)
                self.assertNotEqual(bad.returncode,0)
                self.assertNotIn('PGRAZOR_LAUNCH_OK=1',bad.stdout)
                self.assertTrue(stopped.is_file()); stopped.unlink()
                self.assertTrue(flag.is_file())
                self.assertTrue((pending/'pgrazor/injection-off').is_file())
            # Staged vanilla flag stays intact during launch, and rearm restores vanilla without force-stop.
            flag.unlink(); (pending/'pgrazor/injection-off').unlink()
            rearmed = run('rearm')
            self.assertEqual(rearmed.returncode, 0, rearmed.stdout + rearmed.stderr)
            self.assertIn('PGRAZOR_TOGGLE_OK=rearmed_off', rearmed.stdout)
            self.assertFalse(stopped.exists())
            self.assertTrue(flag.is_file())
            self.assertTrue((pending/'pgrazor/injection-off').is_file())


if __name__ == '__main__':
    unittest.main()

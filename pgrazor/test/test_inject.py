"""Offline checks for the ptrace injector: outcome parsing, and the real stop logic on host processes."""
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile
import unittest

from test_control_java import java_tools

ROOT = Path(__file__).resolve().parents[1]

# remote.c only builds for arm64, so the architecture-neutral stop logic is lifted out of it.
HARNESS_HEAD = r'''
#define _GNU_SOURCE
#include <errno.h>
#include <linux/ptrace.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>
long ptrace(int, ...);
typedef struct { pid_t pid; int seized, stopped, exited, detached; uint64_t deferred_signals; } PgrazorTrace;
'''
HARNESS_MAIN = r'''
#define CHECK(x) do { if (!(x)) { fprintf(stderr, "line %d: %s (errno %d)\n", __LINE__, #x, errno); kill(child, SIGKILL); exit(1); } } while (0)
static void run(int seize) {
    pid_t child = fork();
    if (!child) { for (;;) poll(NULL, 0, -1); }
    usleep(100000);
    PgrazorTrace t = {.pid = child, .seized = seize};
    if (seize) { CHECK(!ptrace(PTRACE_SEIZE, child, 0, PTRACE_O_TRACESYSGOOD)); CHECK(!stop_running(&t)); }
    else { CHECK(!ptrace(PTRACE_ATTACH, child, 0, 0)); CHECK(!await_requested_stop(&t));
           CHECK(!ptrace(PTRACE_SETOPTIONS, child, 0, PTRACE_O_TRACESYSGOOD)); }
    CHECK(t.stopped && !t.deferred_signals);

    /* The boundary walk: an idle thread never reaches a syscall stop, so it is stopped by request. */
    int status = 0;
    for (int i = 0; i < 4 && status != -3; i++) {
        CHECK(!ptrace(PTRACE_SYSCALL, child, 0, 0));
        status = wait_stop_ms(&t, 200);
        CHECK(status == -3 || WSTOPSIG(status) == (SIGTRAP | 0x80));
    }
    CHECK(status == -3);
    t.stopped = 0;
    CHECK(!stop_running(&t) && t.stopped);
    /* Nothing may be left pending: it would interrupt the first remote call. */
    CHECK(!ptrace(PTRACE_CONT, child, 0, 0));
    CHECK(wait_stop_ms(&t, 200) == -3);

    /* A signal for the game that arrives before the requested stop is remembered, not lost. */
    CHECK(!kill(child, SIGUSR1));
    usleep(100000);
    t.stopped = 0;
    CHECK(!stop_running(&t));
    CHECK(t.deferred_signals == UINT64_C(1) << (SIGUSR1 - 1));
    CHECK(!ptrace(PTRACE_CONT, child, 0, 0));
    CHECK(wait_stop_ms(&t, 200) == -3);
    kill(child, SIGKILL);
    CHECK(wait_stop_ms(&t, 2000) == -2 && t.exited);
}
int main(void) { run(0); run(1); puts("PASS stop logic"); return 0; }
'''


class InjectTests(unittest.TestCase):
    def test_outcome_and_wait_script(self):
        compiler, runtime = java_tools()
        with tempfile.TemporaryDirectory(prefix='pgrazor-inject-outcome-') as work:
            base = ROOT / 'root-installer'
            built = subprocess.run([str(compiler), '-encoding', 'UTF-8', '-d', work,
                                    str(base / 'src/dev/pgrazor/root/InjectOutcome.java'),
                                    str(base / 'test/InjectOutcomeTest.java')], capture_output=True, text=True)
            self.assertEqual(built.returncode, 0, built.stderr)

            def java(*args):
                return subprocess.run([str(runtime), '-cp', work, 'dev.pgrazor.root.InjectOutcomeTest', *args],
                                      capture_output=True, text=True, timeout=20)
            checked = java()
            self.assertEqual(checked.returncode, 0, checked.stderr)
            shell = shutil.which('sh')
            if not shell:
                self.skipTest('outcome parsing passed; POSIX shell unavailable')
            script = java('41:907').stdout.replace('/data/data/example.game/', './').replace('/proc/41/root', '/missing')
            log = Path(work) / 'code_cache/pgrazor-root/trace.log'
            log.parent.mkdir(parents=True)
            log.write_text('1 outcome 41:12 failed earlier\n2 outcome 41:907 ok\n3 outcome 7:907 other\n')
            result = subprocess.run([shell, '-c', script], cwd=work, capture_output=True, text=True, timeout=20)
            self.assertEqual(result.stdout.strip(), '2 outcome 41:907 ok')

    def test_stop_logic_on_real_processes(self):
        compiler = shutil.which('cc') or shutil.which('gcc') or shutil.which('clang')
        if platform.system() != 'Linux' or not compiler:
            self.skipTest('needs Linux ptrace and a host C compiler')
        source = (ROOT / 'native/inject/remote.c').read_text(encoding='utf-8')
        clock = source[source.index('static uint64_t now_ms('):source.index('/* ----', source.index('static uint64_t now_ms('))]
        stops = source[source.index('/* Waits until the tracee stops'):source.index('/* Syscalls a main thread')]
        with tempfile.TemporaryDirectory(prefix='pgrazor-inject-stop-') as work:
            path = Path(work) / 'stop.c'
            path.write_text(HARNESS_HEAD + clock + stops + HARNESS_MAIN, encoding='utf-8')
            built = subprocess.run([compiler, '-O1', '-o', str(Path(work) / 'stop'), str(path)], capture_output=True, text=True)
            self.assertEqual(built.returncode, 0, built.stderr)
            result = subprocess.run([str(Path(work) / 'stop')], capture_output=True, text=True, timeout=60)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn('PASS', result.stdout)


if __name__ == '__main__':
    unittest.main()

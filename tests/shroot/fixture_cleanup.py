"""Keep the workload failure and still attempt every independent release and receipt."""
from contextlib import contextmanager
import json
import sys


def finish_scratch_suite(suite):
    """Release device staging after a completed one-shot workload, never its installed store."""
    cleanup = ReportedCleanup(suite.report)
    if suite.executor.mode != 'local':  # The local executor removes its private tree at close.
        if sys.exc_info()[1] is None and suite.report.get('passed'):
            with cleanup.step('remove fixture workspace'):
                if suite.base != suite.executor.root:
                    raise ValueError('Fixture directory does not belong to this executor')
                suite.command(['rm', '-rf', '--', suite.base], quiet=True)
                suite.report['workspaceRemoved'] = True
        else:
            # A transport exception is not proof that the guest stopped using its files.
            suite.report['workspaceRetained'] = suite.base
    cleanup.finish(suite.finish)


class ReportedCleanup:
    def __init__(self, report):
        self.report = report
        self.errors = report.setdefault("cleanupErrors", [])

    @contextmanager
    def step(self, name):
        try:
            yield
        except Exception as error:
            self.errors.append(f"{name}: {type(error).__name__}: {error}")
            self.report["passed"] = False

    def finish(self, save):
        primary = sys.exc_info()[1]
        if primary is not None:
            self.report.setdefault("failure", str(primary))
        if self.errors or primary is not None:
            self.report["passed"] = False
        with self.step("finalize report"):
            save()
        if self.errors:
            detail = "; ".join(self.errors)
            if primary is None:
                raise RuntimeError(detail)
            primary.add_note(detail)

    def write(self, *paths):
        def save():
            for path in paths:
                with self.step(f"write {path.name}"):
                    path.write_text(json.dumps(self.report, indent=2) + "\n")
        self.finish(save)

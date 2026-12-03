import subprocess
import unittest
from unittest.mock import patch

from clean_pr_artifacts import REPO, WORKFLOW, eligible, request, verified


class CleanupTest(unittest.TestCase):
    def setUp(self):
        repo = dict(id=12, full_name=REPO)
        self.pr = dict(number=4, state="closed", created_at="2026-01-01", merged_at="2026-01-03",
                       merge_commit_sha="merge", base=dict(repo=repo, ref="main"), head=dict(repo=repo, ref="work"))
        self.run = dict(id=301, event="pull_request", status="completed", path=WORKFLOW, created_at="2026-01-02",
                        head_sha="abc", head_branch="work", repository=repo, head_repository=repo)
        self.job = dict(id=420, run_id=301, head_sha="abc", name="windows", status="completed", steps=[
            dict(name="Upload Windows ZIP", conclusion="success"),
            dict(name="Windows ZIP / PR 4 / abc / artifact 92", conclusion="success")])
        self.art = dict(id=92, name="CollectionsApp-1.26.0-windows", expired=False,
                        workflow_run=dict(id=301, head_sha="abc", head_branch="work", repository_id=12, head_repository_id=12))

    def test_exact_upload(self):
        self.assertTrue(eligible(self.pr, "merge"))
        self.assertEqual(verified(self.run, [self.job], [self.art], self.pr, "abc"), [(92, 420)])

    def test_wrong_or_open_pr(self):
        for change in [dict(state="open"), dict(merged_at=None), dict(merge_commit_sha="other"),
                       dict(head=dict(ref="work", repo=dict(id=13, full_name="fork/collections-app")))]:
            self.assertFalse(eligible(dict(self.pr, **change), "merge"))

    def test_ambiguous_provenance(self):
        for run in [dict(self.run, event="push"), dict(self.run, head_repository=None)]:
            self.assertFalse(verified(run, [self.job], [self.art], self.pr, "abc"))
        for job in [dict(self.job, run_id=999), dict(self.job, steps=[]), dict(self.job, head_sha="other")]:
            self.assertFalse(verified(self.run, [job], [self.art], self.pr, "abc"))
        for art in [dict(self.art, id=123), dict(self.art, expired=True), dict(self.art, workflow_run={})]:
            self.assertFalse(verified(self.run, [self.job], [art], self.pr, "abc"))
        self.assertFalse(verified(self.run, [self.job], [self.art], dict(self.pr, number=5), "abc"))

    @patch("clean_pr_artifacts.subprocess.run")
    def test_repeated_delete(self, run):
        run.return_value = subprocess.CompletedProcess([], 1, "", "gh: Not Found (HTTP 404)")
        request("actions/artifacts/92", delete=True)
        run.return_value.stderr = "gh: Forbidden (HTTP 403)"
        with self.assertRaises(RuntimeError):
            request("actions/artifacts/92", delete=True)

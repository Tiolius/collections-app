import unittest
from unittest.mock import call, patch

import clean_pr_previews


class CleanPrPreviewsTest(unittest.TestCase):
    def test_removes_only_matching_previews_of_prs_merged_into_main(self):
        first = "pr-46-" + "a" * 40
        second = "pr-46-" + "b" * 40
        third = "pr-47-" + "c" * 40
        releases = [
            {"tag_name": tag, "prerelease": True}
            for tag in (first, second, third, "pr-48-" + "d" * 40,
                        "pr-49-" + "e" * 40, "pr-50-short", "v2.0.0-beta")
        ]
        releases.append({"tag_name": "pr-51-" + "f" * 40, "prerelease": False})
        pulls = {
            "pulls/46": {"merged": True, "base": {"ref": "main"}},
            "pulls/47": {"merged": True, "base": {"ref": "main"}},
            "pulls/48": {"merged": False, "base": {"ref": "main"}},
            "pulls/49": {"merged": True, "base": {"ref": "work"}},
        }
        with (patch.object(clean_pr_previews, "all_releases", return_value=releases),
              patch.object(clean_pr_previews, "api", side_effect=pulls.__getitem__) as api,
              patch.object(clean_pr_previews.subprocess, "run") as run):
            clean_pr_previews.clean_previews()

        self.assertEqual(api.call_args_list, [call(path) for path in pulls])
        self.assertEqual(run.call_args_list, [
            call(["gh", "release", "delete", tag, "--repo", "Tiolius/collections-app",
                  "--yes", "--cleanup-tag"], check=True)
            for tag in (first, second, third)
        ])

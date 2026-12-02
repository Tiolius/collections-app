import unittest

from retain_releases import plan, verify_asset


def release(i):
    return dict(id=i, published_at=f"2026-01-{i:02d}T00:00:00Z", tag_name=f"v1.0.{20-i}",
                draft=False, prerelease=False)


class RetentionTest(unittest.TestCase):
    def test_published_order_excludes_drafts_and_prereleases(self):
        items = [release(i) for i in [2, 1, 4, 3]]
        keep, remove = plan(items + [dict(release(5), draft=True, published_at=None),
                                     dict(release(6), prerelease=True)], 4)
        self.assertEqual([r[1] for r in keep], [4, 3, 2])
        self.assertEqual([r[1] for r in remove], [1])

    def test_latest_and_ambiguous_cutoff_stop_cleanup(self):
        items = [release(i) for i in range(1, 5)]
        with self.assertRaises(ValueError):
            plan(items, 1)
        items[0]["published_at"] = items[1]["published_at"]
        with self.assertRaises(ValueError):
            plan(items, 4)

    def test_expected_uploaded_asset_must_match(self):
        item = release(1)
        asset = dict(name="CollectionsApp-1.0.19-windows.zip", state="uploaded", size=12, digest="sha256:test")
        item["assets"] = [asset]
        verify_asset(item, item["tag_name"], 12, asset["digest"])
        for assets in ([], [dict(asset, state="starter")], [dict(asset, digest="other")], [dict(asset, size=0)]):
            with self.assertRaises(ValueError):
                verify_asset(dict(item, assets=assets), item["tag_name"], 12, asset["digest"])

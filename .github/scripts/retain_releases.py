"""Keep the three most recently published stable Collections App releases."""
import argparse
import hashlib
import json
import re
import subprocess
from datetime import datetime
from pathlib import Path
from urllib.parse import quote

REPO = "repos/Tiolius/collections-app"


def api(path):
    return json.loads(subprocess.check_output(["gh", "api", f"{REPO}/{path}"]))


def all_releases():
    lines = subprocess.check_output(["gh", "api", "--paginate", f"{REPO}/releases?per_page=100",
                                     "--jq", ".[] | @json"], text=True)
    return [json.loads(line) for line in lines.splitlines()]


def plan(releases, latest):
    stable = []
    ids = set()
    for release in releases:
        rid = release["id"]
        if type(rid) is not int or rid <= 0 or rid in ids:
            raise ValueError("Invalid or repeated release ID")
        ids.add(rid)
        if type(release["draft"]) is not bool or type(release["prerelease"]) is not bool:
            raise ValueError("Unknown publication state")
        if not release["draft"] and not release["prerelease"]:
            published = datetime.fromisoformat(release["published_at"].replace("Z", "+00:00"))
            if published.tzinfo is None:
                raise ValueError("Missing publication timezone")
            stable.append((published, rid, release["tag_name"]))
    stable.sort(reverse=True)
    if len(stable) > 3 and stable[2][0] == stable[3][0]:
        raise ValueError("Ambiguous publication order at the retention boundary")
    keep, old = stable[:3], stable[3:]
    if latest not in [r[1] for r in keep]:
        raise ValueError("GitHub Latest is outside the retention set")
    return keep, old


def verify_asset(release, tag, size, digest):
    expected = f"CollectionsApp-{tag[1:]}-windows.zip"
    matches = [a for a in release["assets"] if a["name"] == expected]
    if (release["tag_name"] != tag or release["draft"] or release["prerelease"] or
            len(matches) != 1 or matches[0]["state"] != "uploaded" or size <= 0 or
            matches[0]["size"] != size or matches[0]["digest"] != digest):
        raise ValueError("Latest release or uploaded Windows ZIP does not match this build")


def tag_ref(tag):
    ref = api("git/ref/tags/" + quote(tag, safe=""))
    if ref["ref"] != "refs/tags/" + tag:
        raise ValueError("Missing exact Git tag: " + tag)
    return ref["object"]["sha"]


def retain(tag, archive, apply):
    if not re.fullmatch(r"v[0-9]+\.[0-9]+\.[0-9]+", tag):
        raise ValueError("Unexpected version")
    size = archive.stat().st_size
    with archive.open("rb") as stream:
        digest = "sha256:" + hashlib.file_digest(stream, "sha256").hexdigest()

    def snapshot():
        releases = all_releases()
        latest = api("releases/latest")
        verify_asset(latest, tag, size, digest)
        return plan(releases, latest["id"])

    keep, old = snapshot()
    print("Keep:", [r[2] for r in keep], "Candidates:", [r[2] for r in old], flush=True)
    refs = {tag: tag_ref(tag) for _, _, tag in old}
    if not apply:
        return
    remaining = old.copy()
    for candidate in old:
        if snapshot() != (keep, remaining):
            raise ValueError("Release list changed; stopping")
        date, rid, name = candidate
        release = api(f"releases/{rid}")
        if (release["id"] != rid or release["tag_name"] != name or release["draft"] is not False or
                release["prerelease"] is not False or datetime.fromisoformat(release["published_at"]) != date or
                tag_ref(name) != refs[name]):
            raise ValueError("Release or Git tag changed: " + name)
        subprocess.run(["gh", "api", "--method", "DELETE", f"{REPO}/releases/{rid}"], check=True)
        print("Deleted release:", name, rid, flush=True)
        remaining.remove(candidate)
    if snapshot() != (keep, []) or any(tag_ref(name) != sha for name, sha in refs.items()):
        raise ValueError("Final release or tag verification failed")
    print("Verified retained releases and original Git tag references.", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tag")
    parser.add_argument("archive", type=Path)
    parser.add_argument("--apply", action="store_true")
    args = parser.parse_args()
    retain(args.tag, args.archive, args.apply)

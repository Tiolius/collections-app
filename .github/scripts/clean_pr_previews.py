"""Delete Windows previews and their tags after the corresponding PR merges."""
import re
import subprocess

from retain_releases import REPO, all_releases, api


def clean_previews():
    merged = {}
    for release in all_releases():
        tag = release["tag_name"]
        match = re.fullmatch(r"pr-([1-9][0-9]*)-[0-9a-f]{40}", tag)
        if release["prerelease"] is not True or not match:
            continue
        number = match[1]
        if number not in merged:
            pull = api(f"pulls/{number}")
            merged[number] = pull["merged"] is True and pull["base"]["ref"] == "main"
        if merged[number]:
            subprocess.run(
                ["gh", "release", "delete", tag, "--repo", REPO.removeprefix("repos/"),
                 "--yes", "--cleanup-tag"],
                check=True,
            )


if __name__ == "__main__":
    clean_previews()

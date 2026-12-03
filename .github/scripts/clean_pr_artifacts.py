"""Remove Windows ZIPs identified by the upload step of a merged Collections App PR."""
import argparse
import json
import re
import subprocess

REPO = "Tiolius/collections-app"
BASE = "repos/" + REPO
WORKFLOW = ".github/workflows/windows.yml"


def request(path, *, pages=False, selector=".[]", delete=False):
    cmd = ["gh", "api", BASE + "/" + path]
    if pages:
        cmd += ["--paginate", "--jq", selector + " | @json"]
    if delete:
        cmd += ["--method", "DELETE"]
    result = subprocess.run(cmd, text=True, capture_output=True)
    if result.returncode:
        if delete and "(HTTP 404)" in result.stderr:
            return
        raise RuntimeError(f"GitHub API failed for {path}")
    if pages:
        return [json.loads(line) for line in result.stdout.splitlines()]
    if not delete:
        return json.loads(result.stdout)


def eligible(pr, merge):
    return (pr["state"] == "closed" and pr["merged_at"] and pr["merge_commit_sha"] == merge
            and pr["base"]["ref"] == "main" and pr["head"]["ref"] == "work"
            and all(pr[side]["repo"] and pr[side]["repo"]["full_name"] == REPO for side in ("head", "base"))
            and pr["head"]["repo"]["id"] == pr["base"]["repo"]["id"])


def verified(run, jobs, artifacts, pr, sha):
    repo_id = pr["base"]["repo"]["id"]
    if (run["event"] != "pull_request" or run["status"] != "completed" or run["path"] != WORKFLOW
            or run["head_branch"] != "work" or run["head_sha"] != sha
            or any((run[key] or {}).get("id") != repo_id for key in ("repository", "head_repository"))
            or not pr["created_at"] <= run["created_at"] <= pr["merged_at"]):
        return []
    result = []
    for job in jobs:
        if (job["run_id"] != run["id"] or job["head_sha"] != sha or job["name"] != "windows"
                or job["status"] != "completed"):
            continue
        for artifact in artifacts:
            aid = artifact["id"]
            if type(aid) is not int or aid <= 0 or artifact["expired"] or not re.fullmatch(
                    r"CollectionsApp-[0-9]+\.[0-9]+\.[0-9]+-windows", artifact["name"]):
                continue
            origin = artifact.get("workflow_run") or {}
            if (origin.get("id") != run["id"] or origin.get("head_sha") != sha or origin.get("head_branch") != "work"
                    or any(origin.get(k) != repo_id for k in ("repository_id", "head_repository_id"))):
                continue
            # This completed step immediately follows upload-artifact; its name contains the action's artifact-id output.
            receipt = f"Windows ZIP / PR {pr['number']} / {sha} / artifact {aid}"
            steps = job["steps"]
            for before, after in zip(steps, steps[1:]):
                if (before["name"] == "Upload Windows ZIP" and before["conclusion"] == "success"
                        and after["name"] == receipt and after["conclusion"] == "success"):
                    result.append((aid, job["id"]))
    return result


def clean(merge, apply):
    if not re.fullmatch("[0-9a-f]{40}", merge):
        raise ValueError("Expected a full merge SHA")
    associated = request(f"commits/{merge}/pulls?per_page=100", pages=True)
    matches = [p for p in associated if eligible(p, merge)]
    if len(matches) != 1:
        print("No unique merged work → main PR for", merge)
        return
    number = matches[0]["number"]
    pr = request(f"pulls/{number}")
    if not eligible(pr, merge):
        raise ValueError("PR identity changed")
    commits = request(f"pulls/{number}/commits?per_page=100", pages=True)
    if len(commits) != pr["commits"]:
        raise ValueError("Incomplete PR commit list")
    for commit in commits:
        sha = commit["sha"]
        runs = request(f"actions/workflows/windows.yml/runs?event=pull_request&head_sha={sha}&per_page=100",
                       pages=True, selector=".workflow_runs[]")
        for run in runs:
            rid = run["id"]
            artifacts = request(f"actions/runs/{rid}/artifacts?per_page=100", pages=True, selector=".artifacts[]")
            if not artifacts:
                continue
            jobs = request(f"actions/runs/{rid}/jobs?filter=all&per_page=100", pages=True, selector=".jobs[]")
            candidates = verified(run, jobs, artifacts, pr, sha)
            if not candidates:
                print(f"Skip run {rid}: no verified Windows ZIP for PR {number}")
            for aid, job in candidates:
                print(f"{'Delete' if apply else 'Would delete'} artifact {aid}, job {job}, run {rid}, PR {number}, {sha}")
                if apply:
                    request(f"actions/artifacts/{aid}", delete=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("merge_sha")
    parser.add_argument("--apply", action="store_true")
    args = parser.parse_args()
    clean(args.merge_sha, args.apply)

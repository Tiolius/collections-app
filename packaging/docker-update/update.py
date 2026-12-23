#!/usr/bin/env python3
"""Build a stable Collections App release and replace the local Compose container."""
import json
import logging
import os
import re
import shutil
import stat
import subprocess
import tempfile
import time
from pathlib import Path
from urllib.request import ProxyHandler, Request, build_opener

PROJECT = Path("/opt/collections-app")
STATE = Path("/var/lib/collections-app-update")
REQUEST = STATE / "inbox/request"
STATUS = STATE / "status/current"
JOURNAL = STATE / "transaction.json"
BACKUP = STATE / "backup"
DATA = PROJECT / "data"
CONTAINER = "collections-app"
REPO = "https://github.com/Tiolius/collections-app.git"
RELEASE = "https://api.github.com/repos/Tiolius/collections-app/releases/latest"
VERSION = r"[0-9]{1,9}\.[0-9]{1,9}\.[0-9]{1,9}"
HTTP = build_opener(ProxyHandler({}))


def run(*args, capture=False, timeout=1200):
    return subprocess.run(args, check=True, cwd=PROJECT, text=True,
                          stdout=subprocess.PIPE if capture else None, timeout=timeout).stdout


def compose(*args):
    files = ["-f", "docker-compose.yml"]
    if (PROJECT / "docker-compose.override.yml").is_file():
        files.extend(["-f", "docker-compose.override.yml"])
    files.extend(["-f", str(STATE / "compose.yml")])
    run("docker", "compose", *files, *args)


def write(path, text, mode=0o600):
    temporary = path.with_suffix(".tmp")
    temporary.write_text(text)
    temporary.chmod(mode)
    temporary.replace(path)


def state(request, phase):
    write(STATUS, f"{request} {phase}\n", 0o644)


def request():
    # The container can write into the inbox. Accept only a small regular file.
    try:
        fd = os.open(REQUEST, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    except FileNotFoundError:
        return None
    except OSError:
        REQUEST.unlink(missing_ok=True)
        raise
    with os.fdopen(fd, "rb") as stream:
        if not stat.S_ISREG(os.fstat(stream.fileno()).st_mode):
            raise ValueError("Invalid request file")
        content = stream.read(128)
    match = re.fullmatch(rb"([0-9a-f-]{36}) (" + VERSION.encode() + rb")\n", content)
    if match is None:
        raise ValueError("Invalid update request")
    return tuple(value.decode() for value in match.groups())


def current_version():
    with HTTP.open("http://127.0.0.1:47321/login", timeout=3) as response:
        page = response.read(256_000).decode()
    match = re.search(r'<meta name="collections-version" content="(' + VERSION + r')">', page)
    if not match:
        raise ValueError("Could not read the version from the login page")
    return match[1]


def version_tuple(value):
    return tuple(map(int, value.split(".")))


def verify_release(version):
    with HTTP.open(Request(RELEASE, headers={"Accept": "application/vnd.github+json"}), timeout=20) as response:
        release = json.load(response)
    if release.get("tag_name") != "v" + version or release.get("draft") is not False or release.get("prerelease") is not False:
        raise ValueError("Requested version is not the current stable release")


def container():
    info = json.loads(run("docker", "inspect", CONTAINER, capture=True))[0]
    data_mount = next(mount for mount in info["Mounts"] if mount["Destination"] == "/data")
    if data_mount["Type"] != "bind" or Path(data_mount["Source"]).resolve() != DATA or DATA.is_symlink():
        raise ValueError("Container must use the installation's data directory")
    return info["Config"]["Image"], info["Image"]


def wait_for(version):
    deadline = time.monotonic() + 75
    while time.monotonic() < deadline:
        try:
            if current_version() == version:
                return
        except (ValueError, OSError):
            pass
        time.sleep(2)
    raise RuntimeError(f"Version {version} did not become ready")


def rollback(transaction):
    compose("stop", "web")
    if transaction["backup_ready"]:
        with tempfile.TemporaryDirectory(prefix=".update-restore-", dir=PROJECT) as directory:
            restored = Path(directory) / "data"
            shutil.copytree(BACKUP, restored, symlinks=True)
            DATA.rename(Path(directory) / "failed")
            try:
                restored.rename(DATA)
            except OSError:
                (Path(directory) / "failed").rename(DATA)
                raise
    run("docker", "image", "tag", transaction["old_image"], transaction["image"])
    compose("up", "-d", "--no-build", "--force-recreate", "web")
    wait_for(transaction["old_version"])


def finish_transaction():
    transaction = json.loads(JOURNAL.read_text())
    request_id = transaction["id"]
    if STATUS.read_text().strip() == f"{request_id} done":
        try:
            if BACKUP.exists():
                shutil.rmtree(BACKUP)
        except OSError as error:
            logging.warning("Backup cleanup failed after a successful update: %s", error)
        try:
            run("docker", "builder", "prune", "--force", timeout=60)
        except (subprocess.SubprocessError, OSError) as error:
            logging.warning("Docker build cache cleanup failed after a successful update: %s", error)
    else:
        rollback(transaction)
        state(request_id, "failed")
    REQUEST.unlink(missing_ok=True)
    JOURNAL.unlink()


def install(request_id, version):
    old_version = current_version()
    if version_tuple(version) <= version_tuple(old_version):
        raise ValueError("Update must be newer than the running version")
    verify_release(version)
    image, old_image = container()
    staging = "collections-app-update:" + version
    with tempfile.TemporaryDirectory(prefix="build-", dir=STATE) as directory:
        ref = f"refs/tags/v{version}"
        run("git", "init", "-q", directory)
        run("git", "-C", directory, "fetch", "--depth=1", REPO, f"{ref}:{ref}")
        run("git", "-C", directory, "checkout", "--detach", ref)
        run("docker", "build", "--tag", staging, directory)

    transaction = {"id": request_id, "old_version": old_version, "image": image,
                   "old_image": old_image, "backup_ready": False}
    write(JOURNAL, json.dumps(transaction))
    state(request_id, "restarting")
    compose("stop", "web")
    with tempfile.TemporaryDirectory(prefix="backup-", dir=STATE) as directory:
        snapshot = Path(directory) / "data"
        shutil.copytree(DATA, snapshot, symlinks=True)
        if BACKUP.exists():
            shutil.rmtree(BACKUP)
        snapshot.rename(BACKUP)
    transaction["backup_ready"] = True
    write(JOURNAL, json.dumps(transaction))
    run("docker", "image", "tag", staging, image)
    compose("up", "-d", "--no-build", "--force-recreate", "web")
    wait_for(version)
    state(request_id, "done")


def main():
    if JOURNAL.exists():
        finish_transaction()
        return
    try:
        pending = request()
    except (ValueError, OSError):
        if not REQUEST.is_dir():
            REQUEST.unlink(missing_ok=True)
        raise
    if pending is None:
        return

    request_id, version = pending
    state(request_id, "building")
    try:
        install(request_id, version)
    except Exception:
        if JOURNAL.exists():
            finish_transaction()
        else:
            state(request_id, "failed")
            REQUEST.unlink(missing_ok=True)
        raise
    finish_transaction()


if __name__ == "__main__":
    main()

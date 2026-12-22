#!/bin/sh
# Enable the Docker updater on the Ubuntu host.
set -eu
cd /opt/collections-app
test "$(id -u)" = 0
docker compose version >/dev/null
test -d data

install -d -m 0755 /usr/local/lib/collections-app-update
install -d -m 0700 /var/lib/collections-app-update
install -d -m 1777 /var/lib/collections-app-update/inbox
install -d -m 0755 /var/lib/collections-app-update/status
install -m 0644 packaging/docker-update/update.py /usr/local/lib/collections-app-update/update.py
install -m 0644 packaging/docker-update/collections-app-update.service /etc/systemd/system/
install -m 0644 packaging/docker-update/collections-app-update.timer /etc/systemd/system/

cat > /var/lib/collections-app-update/compose.yml <<'YAML'
services:
  web:
    environment:
      DOCKER_UPDATER_DIRECTORY: /run/collections-update
    volumes:
      - /var/lib/collections-app-update/inbox:/run/collections-update/inbox
      - /var/lib/collections-app-update/status:/run/collections-update/status:ro
YAML

set -- -f docker-compose.yml
if [ -f docker-compose.override.yml ]; then
    set -- "$@" -f docker-compose.override.yml
fi
docker compose "$@" -f /var/lib/collections-app-update/compose.yml up -d --build
systemctl daemon-reload
systemctl enable --now collections-app-update.timer

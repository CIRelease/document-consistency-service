#!/usr/bin/env bash
# Resets the development repository for a demo or an evaluation run:
#   - drops and recreates the dev schema `consistency` (never `consistency_test`); Flyway recreates the tables and
#     the default workspace when the app next starts;
#   - deletes the stored-files directory;
#   - keeps llm-cache/, so replies already paid for are reused.
#
# Usage: scripts/reset-demo.sh --yes
#
# Connection details come from environment variables only (never from application-local.yaml):
#   DB_HOST (default 127.0.0.1), DB_PORT (default 3306), DB_USERNAME (default root), DB_PASSWORD (optional),
#   STORAGE_DIR (default data/files, relative to the repository root), APP_PORT (default 8080).
# The password is passed to the mysql client through MYSQL_PWD and is never printed.

set -euo pipefail

SCHEMA="consistency"   # Hard-coded on purpose: this script must never touch consistency_test.
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
DB_HOST="${DB_HOST:-127.0.0.1}"
DB_PORT="${DB_PORT:-3306}"
DB_USERNAME="${DB_USERNAME:-root}"
APP_PORT="${APP_PORT:-8080}"
STORAGE_DIR="${STORAGE_DIR:-data/files}"

describe() {
    echo "This will:"
    echo "  - drop and recreate the MySQL schema '${SCHEMA}' on ${DB_HOST}:${DB_PORT} as ${DB_USERNAME}"
    echo "  - delete the stored files in ${STORAGE_DIR} (under ${REPO_ROOT})"
    echo "  - keep llm-cache/"
}

if [[ "${1:-}" != "--yes" || $# -ne 1 ]]; then
    describe
    echo
    echo "Refusing to run without --yes: scripts/reset-demo.sh --yes" >&2
    exit 1
fi

if [[ "${SCHEMA}" != "consistency" ]]; then
    echo "Refusing: the schema must be 'consistency'." >&2
    exit 1
fi

if curl -sf --max-time 2 "http://localhost:${APP_PORT}/actuator/health" > /dev/null 2>&1; then
    echo "Refusing: the app is running on port ${APP_PORT}. Stop it first, then run this again." >&2
    exit 1
fi

# Resolve the storage directory and make sure it is inside the repository, and not the repository itself.
case "${STORAGE_DIR}" in
    "" | "/" | ".")
        echo "Refusing: STORAGE_DIR '${STORAGE_DIR}' is not a safe directory to delete." >&2
        exit 1
        ;;
    /*) storage_path="${STORAGE_DIR}" ;;
    *) storage_path="${REPO_ROOT}/${STORAGE_DIR}" ;;
esac
if [[ -e "${storage_path}" ]]; then
    storage_path="$(cd "${storage_path}" && pwd -P)"
fi
if [[ "${storage_path}" != "${REPO_ROOT}/"* || "${storage_path}" == "${REPO_ROOT}" \
        || "${storage_path}" == "${REPO_ROOT}/llm-cache"* || "${storage_path}" == "${REPO_ROOT}/src"* ]]; then
    echo "Refusing: STORAGE_DIR must be a directory inside the repository, not llm-cache/ or src/." >&2
    exit 1
fi

describe
echo

if [[ -n "${DB_PASSWORD:-}" ]]; then
    export MYSQL_PWD="${DB_PASSWORD}"
fi
mysql --host="${DB_HOST}" --port="${DB_PORT}" --user="${DB_USERNAME}" --batch --silent -e \
    "DROP DATABASE IF EXISTS \`${SCHEMA}\`; CREATE DATABASE \`${SCHEMA}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"
unset MYSQL_PWD
echo "Schema '${SCHEMA}' recreated (empty; the app's migrations run on the next start)."

if [[ -d "${storage_path}" ]]; then
    rm -rf -- "${storage_path}"
    echo "Deleted stored files in ${storage_path}."
else
    echo "No stored files at ${storage_path}."
fi
echo "Kept llm-cache/. Start the app, then run: python3 scripts/seed.py --demo"

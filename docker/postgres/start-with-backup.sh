#!/usr/bin/env bash
set -euo pipefail

case "${1:-}" in
    postgres|pgbackrest)
        if [[ "$(id -u)" != 0 ]]; then
            echo 'Start the container as root to stage runtime credentials.' >&2
            exit 1
        fi
        if [[ "$(stat -f -c %T /etc/pgbackrest/conf.d)" != tmpfs ]]; then
            echo 'The pgBackRest configuration include directory must use tmpfs.' >&2
            exit 1
        fi
        if [[ ! -s /run/secrets/pgbackrest.conf ]]; then
            echo 'Missing runtime credentials: /run/secrets/pgbackrest.conf.' >&2
            exit 1
        fi
        case "$(stat -c %a /run/secrets/pgbackrest.conf)" in
            400|600) ;;
            *)
                echo 'Runtime credentials must have mode 0400 or 0600.' >&2
                exit 1
                ;;
        esac
        install --owner=postgres --group=postgres --mode=0600 \
            /run/secrets/pgbackrest.conf /etc/pgbackrest/conf.d/credentials.conf
        if [[ "$1" == pgbackrest ]]; then
            exec gosu postgres "$@"
        fi
        ;;
esac

exec /usr/local/bin/docker-entrypoint.sh "$@"

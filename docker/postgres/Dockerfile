FROM postgres:17.11@sha256:3b0cda93be7c8dba2ed484d19393d93845dc3dafb88973e248ba8e6d99d784e1

ARG PGBACKREST_VERSION=2.60.1-1.pgdg13+1

RUN apt-get update \
    && DEBIAN_FRONTEND=noninteractive apt-get install --yes --no-install-recommends \
        "pgbackrest=${PGBACKREST_VERSION}" ca-certificates \
    && rm -rf /var/lib/apt/lists/*

RUN mkdir -p /etc/pgbackrest/conf.d /run/pgbackrest

COPY --chmod=0644 pgbackrest.conf /etc/pgbackrest/pgbackrest.conf
COPY --chmod=0755 start-with-backup.sh /usr/local/bin/start-with-backup.sh

ENTRYPOINT ["/usr/local/bin/start-with-backup.sh"]
CMD ["postgres"]

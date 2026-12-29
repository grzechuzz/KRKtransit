SET LOCAL lock_timeout = '3s';

ALTER TABLE gtfs_schedule.schedule_versions
    ADD COLUMN planner_format SMALLINT NOT NULL DEFAULT 0,
    ADD COLUMN calendar_issue TEXT;

ALTER TABLE gtfs_schedule.routes
    ADD COLUMN route_type SMALLINT;

ALTER TABLE gtfs_schedule.stop_times
    ADD COLUMN pickup_type SMALLINT NOT NULL DEFAULT 0,
    ADD COLUMN drop_off_type SMALLINT NOT NULL DEFAULT 0;

CREATE TABLE gtfs_schedule.service_days (
    version_key BIGINT NOT NULL
        REFERENCES gtfs_schedule.schedule_versions (version_key) ON DELETE CASCADE,
    service_id TEXT NOT NULL,
    service_date DATE NOT NULL,
    PRIMARY KEY (version_key, service_id, service_date)
);

CREATE TABLE gtfs_schedule.schedule_days (
    version_key BIGINT NOT NULL
        REFERENCES gtfs_schedule.schedule_versions (version_key) ON DELETE CASCADE,
    service_date DATE NOT NULL,
    trips_count INTEGER NOT NULL,
    PRIMARY KEY (version_key, service_date)
);

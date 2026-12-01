-- Fixed-size, deployment-local auth counters. No IPs or credentials stored.
CREATE TABLE auth_throttle (
 scope TEXT PRIMARY KEY CHECK(scope IN ('enroll','refresh')),
 minute INTEGER NOT NULL,
 attempts INTEGER NOT NULL CHECK(attempts>=1)
);

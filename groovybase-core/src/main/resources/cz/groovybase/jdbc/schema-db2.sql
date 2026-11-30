-- groovybase tables for IBM Db2
--
-- groovybase creates these tables by itself on its first run. Use this script when they have to
-- exist beforehand, for example because the database user of the application must not run DDL.
-- The table names are the defaults of groovybase.table and groovybase.lock-table.
--
-- NOTE: the column types follow the documentation of the database. The test suite of groovybase
-- does not run against IBM Db2 yet.

CREATE TABLE GB_CHANGELOG (
    SCRIPT_ID VARCHAR(200) NOT NULL,
    SCRIPT_TYPE VARCHAR(10) NOT NULL,
    SCRIPT_VERSION VARCHAR(50),
    DESCRIPTION VARCHAR(200) NOT NULL,
    FILE_NAME VARCHAR(255) NOT NULL,
    CHECKSUM VARCHAR(64) NOT NULL,
    STATUS VARCHAR(10) NOT NULL,
    EXECUTED_AT TIMESTAMP NOT NULL,
    DURATION_MS BIGINT NOT NULL,
    ERROR_MESSAGE VARCHAR(2000),
    EXECUTED_BY VARCHAR(255) NOT NULL,
    EXEC_COUNT INTEGER NOT NULL,
    CONSTRAINT PK_GB_CHANGELOG PRIMARY KEY (SCRIPT_ID)
);

CREATE TABLE GB_LOCK (
    ID INTEGER NOT NULL,
    LOCKED_BY VARCHAR(255),
    LOCKED_AT BIGINT,
    EXPIRES_AT BIGINT,
    CONSTRAINT PK_GB_LOCK PRIMARY KEY (ID)
);

INSERT INTO GB_LOCK (ID) VALUES (1);

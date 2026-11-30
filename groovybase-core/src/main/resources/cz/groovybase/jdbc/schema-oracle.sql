-- groovybase tables for Oracle Database
--
-- groovybase creates these tables by itself on its first run. Use this script when they have to
-- exist beforehand, for example because the database user of the application must not run DDL.
-- The table names are the defaults of groovybase.table and groovybase.lock-table.
--
-- NOTE: the column types follow the documentation of the database. The test suite of groovybase
-- does not run against Oracle Database yet.

CREATE TABLE GB_CHANGELOG (
    SCRIPT_ID VARCHAR2(200 CHAR) NOT NULL,
    SCRIPT_TYPE VARCHAR2(10 CHAR) NOT NULL,
    SCRIPT_VERSION VARCHAR2(50 CHAR),
    DESCRIPTION VARCHAR2(200 CHAR) NOT NULL,
    FILE_NAME VARCHAR2(255 CHAR) NOT NULL,
    CHECKSUM VARCHAR2(64 CHAR) NOT NULL,
    STATUS VARCHAR2(10 CHAR) NOT NULL,
    EXECUTED_AT TIMESTAMP(6) NOT NULL,
    DURATION_MS NUMBER(38) NOT NULL,
    ERROR_MESSAGE VARCHAR2(2000 CHAR),
    EXECUTED_BY VARCHAR2(255 CHAR) NOT NULL,
    EXEC_COUNT NUMBER(38) NOT NULL,
    CONSTRAINT PK_GB_CHANGELOG PRIMARY KEY (SCRIPT_ID)
);

CREATE TABLE GB_LOCK (
    ID NUMBER(38) NOT NULL,
    LOCKED_BY VARCHAR2(255 CHAR),
    LOCKED_AT NUMBER(38),
    EXPIRES_AT NUMBER(38),
    CONSTRAINT PK_GB_LOCK PRIMARY KEY (ID)
);

INSERT INTO GB_LOCK (ID) VALUES (1);

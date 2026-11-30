-- groovybase tables for Microsoft SQL Server
--
-- groovybase creates these tables by itself on its first run. Use this script when they have to
-- exist beforehand, for example because the database user of the application must not run DDL.
-- The table names are the defaults of groovybase.table and groovybase.lock-table.
--
-- NOTE: the column types follow the documentation of the database. The test suite of groovybase
-- does not run against Microsoft SQL Server yet.

CREATE TABLE GB_CHANGELOG (
    SCRIPT_ID NVARCHAR(200) NOT NULL,
    SCRIPT_TYPE NVARCHAR(10) NOT NULL,
    SCRIPT_VERSION NVARCHAR(50),
    DESCRIPTION NVARCHAR(200) NOT NULL,
    FILE_NAME NVARCHAR(255) NOT NULL,
    CHECKSUM NVARCHAR(64) NOT NULL,
    STATUS NVARCHAR(10) NOT NULL,
    EXECUTED_AT DATETIME2 NOT NULL,
    DURATION_MS BIGINT NOT NULL,
    ERROR_MESSAGE NVARCHAR(2000),
    EXECUTED_BY NVARCHAR(255) NOT NULL,
    EXEC_COUNT INT NOT NULL,
    CONSTRAINT PK_GB_CHANGELOG PRIMARY KEY (SCRIPT_ID)
);

CREATE TABLE GB_LOCK (
    ID INT NOT NULL,
    LOCKED_BY NVARCHAR(255),
    LOCKED_AT BIGINT,
    EXPIRES_AT BIGINT,
    CONSTRAINT PK_GB_LOCK PRIMARY KEY (ID)
);

INSERT INTO GB_LOCK (ID) VALUES (1);

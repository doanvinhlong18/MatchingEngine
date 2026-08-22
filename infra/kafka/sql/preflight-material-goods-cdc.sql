SET NOCOUNT ON;

DECLARE @AgentStatus nvarchar(60);
BEGIN TRY
    SELECT TOP (1) @AgentStatus = status_desc
    FROM master.sys.dm_server_services
    WHERE servicename LIKE N'SQL Server Agent%';
END TRY
BEGIN CATCH
    THROW 51010, 'Cannot inspect SQL Server Agent. Run preflight with an account that has VIEW SERVER STATE.', 1;
END CATCH;

IF @AgentStatus IS NULL
    THROW 51011, 'SQL Server Agent service was not found.', 1;
IF @AgentStatus <> N'Running'
    THROW 51012, 'SQL Server Agent is not running.', 1;

IF DB_ID(N'$(DatabaseName)') IS NULL
    THROW 51013, 'Configured database does not exist.', 1;

SELECT @AgentStatus AS SqlServerAgentStatus;
GO

USE [$(DatabaseName)];
GO

IF NOT EXISTS (SELECT 1 FROM sys.databases WHERE database_id = DB_ID() AND is_cdc_enabled = 1)
    THROW 51014, 'Database-level CDC is not enabled.', 1;

DECLARE @RequiredTables TABLE (TableName sysname NOT NULL PRIMARY KEY);
INSERT INTO @RequiredTables (TableName)
VALUES (N'MaterialGoods'), (N'MaterialGoodsConvertUnit'), (N'Unit'), (N'MaterialAlias');

IF EXISTS (
    SELECT 1 FROM @RequiredTables r
    WHERE OBJECT_ID(QUOTENAME(N'dbo') + N'.' + QUOTENAME(r.TableName), N'U') IS NULL
)
BEGIN
    DECLARE @MissingTable sysname = (
        SELECT TOP (1) r.TableName
        FROM @RequiredTables r
        WHERE OBJECT_ID(QUOTENAME(N'dbo') + N'.' + QUOTENAME(r.TableName), N'U') IS NULL
        ORDER BY r.TableName
    );
    DECLARE @MissingTableMessage nvarchar(2048) = CONCAT(
        N'Required table dbo.', @MissingTable,
        N' does not exist. Apply its migration before configuring CDC.'
    );
    THROW 51015, @MissingTableMessage, 1;
END;

IF EXISTS (
    SELECT 1
    FROM @RequiredTables r
    WHERE NOT EXISTS (
        SELECT 1 FROM sys.indexes i
        WHERE i.object_id = OBJECT_ID(QUOTENAME(N'dbo') + N'.' + QUOTENAME(r.TableName))
          AND i.is_primary_key = 1
    )
)
BEGIN
    DECLARE @MissingPrimaryKey sysname = (
        SELECT TOP (1) r.TableName
        FROM @RequiredTables r
        WHERE NOT EXISTS (
            SELECT 1 FROM sys.indexes i
            WHERE i.object_id = OBJECT_ID(QUOTENAME(N'dbo') + N'.' + QUOTENAME(r.TableName))
              AND i.is_primary_key = 1
        )
        ORDER BY r.TableName
    );
    DECLARE @MissingPrimaryKeyMessage nvarchar(2048) = CONCAT(
        N'Required table dbo.', @MissingPrimaryKey, N' does not have a primary key.'
    );
    THROW 51016, @MissingPrimaryKeyMessage, 1;
END;

IF EXISTS (
    SELECT 1 FROM @RequiredTables r
    JOIN sys.tables t ON t.object_id = OBJECT_ID(QUOTENAME(N'dbo') + N'.' + QUOTENAME(r.TableName))
    WHERE t.is_tracked_by_cdc = 0
)
BEGIN
    DECLARE @UntrackedTable sysname = (
        SELECT TOP (1) r.TableName
        FROM @RequiredTables r
        JOIN sys.tables t ON t.object_id = OBJECT_ID(QUOTENAME(N'dbo') + N'.' + QUOTENAME(r.TableName))
        WHERE t.is_tracked_by_cdc = 0
        ORDER BY r.TableName
    );
    DECLARE @UntrackedTableMessage nvarchar(2048) = CONCAT(
        N'Required table dbo.', @UntrackedTable, N' is not tracked by CDC.'
    );
    THROW 51017, @UntrackedTableMessage, 1;
END;

SELECT
    DB_NAME() AS DatabaseName,
    t.name AS TableName,
    CAST(CASE WHEN EXISTS (
        SELECT 1 FROM sys.indexes i WHERE i.object_id = t.object_id AND i.is_primary_key = 1
    ) THEN 1 ELSE 0 END AS bit) AS HasPrimaryKey,
    t.is_tracked_by_cdc AS IsTrackedByCdc
FROM sys.tables t
WHERE t.schema_id = SCHEMA_ID(N'dbo')
  AND t.name IN (N'MaterialGoods', N'MaterialGoodsConvertUnit', N'Unit', N'MaterialAlias')
ORDER BY t.name;
GO

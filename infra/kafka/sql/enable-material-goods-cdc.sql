USE [$(DatabaseName)];
GO
SET NOCOUNT ON;
SET XACT_ABORT ON;
GO

DECLARE @RequiredTables TABLE (TableName sysname NOT NULL PRIMARY KEY);
INSERT INTO @RequiredTables (TableName)
VALUES (N'MaterialGoods'), (N'MaterialGoodsConvertUnit'), (N'Unit'), (N'MaterialAlias');

IF EXISTS (
    SELECT 1
    FROM @RequiredTables r
    WHERE OBJECT_ID(QUOTENAME(N'dbo') + N'.' + QUOTENAME(r.TableName), N'U') IS NULL
)
BEGIN
    DECLARE @MissingTable sysname = (
        SELECT TOP (1) r.TableName
        FROM @RequiredTables r
        WHERE OBJECT_ID(QUOTENAME(N'dbo') + N'.' + QUOTENAME(r.TableName), N'U') IS NULL
        ORDER BY r.TableName
    );
    DECLARE @MissingTableMessage nvarchar(2048) = CONCAT(N'Required table dbo.', @MissingTable, N' does not exist. Apply its migration before enabling CDC.');
    THROW 51000, @MissingTableMessage, 1;
END;

IF EXISTS (
    SELECT 1
    FROM @RequiredTables r
    WHERE NOT EXISTS (
        SELECT 1
        FROM sys.indexes i
        WHERE i.object_id = OBJECT_ID(QUOTENAME(N'dbo') + N'.' + QUOTENAME(r.TableName))
          AND i.is_primary_key = 1
    )
)
BEGIN
    DECLARE @MissingPrimaryKey sysname = (
        SELECT TOP (1) r.TableName
        FROM @RequiredTables r
        WHERE NOT EXISTS (
            SELECT 1
            FROM sys.indexes i
            WHERE i.object_id = OBJECT_ID(QUOTENAME(N'dbo') + N'.' + QUOTENAME(r.TableName))
              AND i.is_primary_key = 1
        )
        ORDER BY r.TableName
    );
    DECLARE @MissingPrimaryKeyMessage nvarchar(2048) = CONCAT(N'Required table dbo.', @MissingPrimaryKey, N' has no primary key.');
    THROW 51001, @MissingPrimaryKeyMessage, 1;
END;
GO

IF NOT EXISTS (SELECT 1 FROM sys.databases WHERE name = DB_NAME() AND is_cdc_enabled = 1)
    EXEC sys.sp_cdc_enable_db;
GO

IF NOT EXISTS (SELECT 1 FROM sys.tables WHERE object_id = OBJECT_ID(N'dbo.MaterialGoods') AND is_tracked_by_cdc = 1)
    EXEC sys.sp_cdc_enable_table @source_schema = N'dbo', @source_name = N'MaterialGoods', @role_name = NULL, @supports_net_changes = 0;
GO
IF NOT EXISTS (SELECT 1 FROM sys.tables WHERE object_id = OBJECT_ID(N'dbo.MaterialGoodsConvertUnit') AND is_tracked_by_cdc = 1)
    EXEC sys.sp_cdc_enable_table @source_schema = N'dbo', @source_name = N'MaterialGoodsConvertUnit', @role_name = NULL, @supports_net_changes = 0;
GO
IF NOT EXISTS (SELECT 1 FROM sys.tables WHERE object_id = OBJECT_ID(N'dbo.Unit') AND is_tracked_by_cdc = 1)
    EXEC sys.sp_cdc_enable_table @source_schema = N'dbo', @source_name = N'Unit', @role_name = NULL, @supports_net_changes = 0;
GO
IF NOT EXISTS (SELECT 1 FROM sys.tables WHERE object_id = OBJECT_ID(N'dbo.MaterialAlias') AND is_tracked_by_cdc = 1)
    EXEC sys.sp_cdc_enable_table @source_schema = N'dbo', @source_name = N'MaterialAlias', @role_name = NULL, @supports_net_changes = 0;
GO

SELECT
    s.name AS SchemaName,
    t.name AS TableName,
    t.is_tracked_by_cdc AS IsTrackedByCdc
FROM sys.tables t
JOIN sys.schemas s ON s.schema_id = t.schema_id
WHERE s.name = N'dbo'
  AND t.name IN (N'MaterialGoods', N'MaterialGoodsConvertUnit', N'Unit', N'MaterialAlias')
ORDER BY t.name;
GO

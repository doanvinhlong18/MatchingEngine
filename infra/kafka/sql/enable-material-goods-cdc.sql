:setvar DatabaseName "REPLACE_WITH_DATABASE_NAME"

USE [$(DatabaseName)];
GO

IF NOT EXISTS (SELECT 1 FROM sys.databases WHERE name = DB_NAME() AND is_cdc_enabled = 1)
BEGIN
    EXEC sys.sp_cdc_enable_db;
END;
GO

IF OBJECT_ID(N'dbo.MaterialGoods', N'U') IS NULL
    THROW 51000, 'dbo.MaterialGoods does not exist.', 1;
IF NOT EXISTS (SELECT 1 FROM sys.tables WHERE object_id = OBJECT_ID(N'dbo.MaterialGoods') AND is_tracked_by_cdc = 1)
    EXEC sys.sp_cdc_enable_table @source_schema = N'dbo', @source_name = N'MaterialGoods', @role_name = NULL, @supports_net_changes = 0;
GO

IF OBJECT_ID(N'dbo.MaterialGoodsConvertUnit', N'U') IS NULL
    THROW 51000, 'dbo.MaterialGoodsConvertUnit does not exist.', 1;
IF NOT EXISTS (SELECT 1 FROM sys.tables WHERE object_id = OBJECT_ID(N'dbo.MaterialGoodsConvertUnit') AND is_tracked_by_cdc = 1)
    EXEC sys.sp_cdc_enable_table @source_schema = N'dbo', @source_name = N'MaterialGoodsConvertUnit', @role_name = NULL, @supports_net_changes = 0;
GO

IF OBJECT_ID(N'dbo.Unit', N'U') IS NULL
    THROW 51000, 'dbo.Unit does not exist.', 1;
IF NOT EXISTS (SELECT 1 FROM sys.tables WHERE object_id = OBJECT_ID(N'dbo.Unit') AND is_tracked_by_cdc = 1)
    EXEC sys.sp_cdc_enable_table @source_schema = N'dbo', @source_name = N'Unit', @role_name = NULL, @supports_net_changes = 0;
GO

SELECT
    s.name AS SchemaName,
    t.name AS TableName,
    t.is_tracked_by_cdc AS IsTrackedByCdc
FROM sys.tables t
JOIN sys.schemas s ON s.schema_id = t.schema_id
WHERE s.name = N'dbo'
  AND t.name IN (N'MaterialGoods', N'MaterialGoodsConvertUnit', N'Unit')
ORDER BY t.name;
GO


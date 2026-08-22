USE [$(DatabaseName)];
GO
SET NOCOUNT ON;

IF HAS_PERMS_BY_NAME(NULL, NULL, N'VIEW SERVER STATE') <> 1
    THROW 51020, 'CDC reader login lacks VIEW SERVER STATE required by Debezium SQL Server Agent status check.', 1;
IF HAS_PERMS_BY_NAME(DB_NAME(), N'DATABASE', N'CONNECT') <> 1
    THROW 51021, 'CDC reader lacks CONNECT.', 1;
IF HAS_PERMS_BY_NAME(DB_NAME(), N'DATABASE', N'VIEW DATABASE STATE') <> 1
    THROW 51022, 'CDC reader lacks VIEW DATABASE STATE.', 1;
IF HAS_PERMS_BY_NAME(N'cdc', N'SCHEMA', N'SELECT') <> 1
    THROW 51023, 'CDC reader lacks SELECT on cdc schema.', 1;
IF HAS_PERMS_BY_NAME(N'dbo.MaterialGoods', N'OBJECT', N'SELECT') <> 1
    THROW 51024, 'CDC reader lacks SELECT on dbo.MaterialGoods.', 1;
IF HAS_PERMS_BY_NAME(N'dbo.MaterialGoodsConvertUnit', N'OBJECT', N'SELECT') <> 1
    THROW 51025, 'CDC reader lacks SELECT on dbo.MaterialGoodsConvertUnit.', 1;
IF HAS_PERMS_BY_NAME(N'dbo.Unit', N'OBJECT', N'SELECT') <> 1
    THROW 51026, 'CDC reader lacks SELECT on dbo.Unit.', 1;
IF HAS_PERMS_BY_NAME(N'dbo.MaterialAlias', N'OBJECT', N'SELECT') <> 1
    THROW 51027, 'CDC reader lacks SELECT on dbo.MaterialAlias.', 1;

SELECT DB_NAME() AS DatabaseName, SUSER_SNAME() AS LoginName, USER_NAME() AS DatabaseUser, CAST(1 AS bit) AS PermissionsValid;
GO

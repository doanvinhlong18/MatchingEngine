USE [$(DatabaseName)];
GO
SET NOCOUNT ON;
SET XACT_ABORT ON;
SET ANSI_NULLS ON;
SET ANSI_PADDING ON;
SET ANSI_WARNINGS ON;
SET ARITHABORT ON;
SET CONCAT_NULL_YIELDS_NULL ON;
SET QUOTED_IDENTIFIER ON;
SET NUMERIC_ROUNDABORT OFF;

IF TRY_CONVERT(uniqueidentifier, N'$(CdcTestCompanyId)') IS NULL
    THROW 51030, 'CDC_TEST_COMPANY_ID must be a valid UUID.', 1;

IF OBJECT_ID(N'dbo.MaterialAlias', N'U') IS NULL
    THROW 51031, 'dbo.MaterialAlias is missing. Apply its migration before running the CDC probe.', 1;

IF EXISTS (SELECT 1 FROM dbo.Unit WHERE ID = CONVERT(uniqueidentifier, N'$(UnitId)'))
 OR EXISTS (SELECT 1 FROM dbo.MaterialGoods WHERE ID = CONVERT(uniqueidentifier, N'$(MaterialGoodsId)'))
 OR EXISTS (SELECT 1 FROM dbo.MaterialGoodsConvertUnit WHERE ID = CONVERT(uniqueidentifier, N'$(ConvertUnitId)'))
 OR EXISTS (SELECT 1 FROM dbo.MaterialAlias WHERE ID = CONVERT(uniqueidentifier, N'$(AliasId)'))
    THROW 51032, 'A generated CDC probe ID already exists.', 1;
GO

INSERT INTO dbo.Unit (ID, CompanyID, UnitName, UnitDescription, IsActive)
VALUES (
    CONVERT(uniqueidentifier, N'$(UnitId)'),
    CONVERT(uniqueidentifier, N'$(CdcTestCompanyId)'),
    N'CDC_PROBE_$(RunToken)',
    N'CDC_PROBE_INSERT',
    1
);
GO
UPDATE dbo.Unit SET UnitDescription = N'CDC_PROBE_UPDATE' WHERE ID = CONVERT(uniqueidentifier, N'$(UnitId)');
GO

INSERT INTO dbo.MaterialGoods (
    ID, CompanyID, MaterialGoodsCode, MaterialGoodsName, MaterialGoodsType,
    UnitID, IsActive, IsFollow, IsSecurity, Description
)
VALUES (
    CONVERT(uniqueidentifier, N'$(MaterialGoodsId)'),
    CONVERT(uniqueidentifier, N'$(CdcTestCompanyId)'),
    N'CDC_PROBE_$(RunToken)',
    N'CDC_PROBE material goods insert',
    0,
    CONVERT(uniqueidentifier, N'$(UnitId)'),
    1, 0, 0,
    N'CDC_PROBE_INSERT'
);
GO
UPDATE dbo.MaterialGoods SET Description = N'CDC_PROBE_UPDATE' WHERE ID = CONVERT(uniqueidentifier, N'$(MaterialGoodsId)');
GO

INSERT INTO dbo.MaterialGoodsConvertUnit (
    ID, OrderNumber, ConvertRate, Formula, Description, UnitID, MaterialGoodsID
)
VALUES (
    CONVERT(uniqueidentifier, N'$(ConvertUnitId)'),
    1, 1, N'*', N'CDC_PROBE_INSERT',
    CONVERT(uniqueidentifier, N'$(UnitId)'),
    CONVERT(uniqueidentifier, N'$(MaterialGoodsId)')
);
GO
UPDATE dbo.MaterialGoodsConvertUnit SET Description = N'CDC_PROBE_UPDATE' WHERE ID = CONVERT(uniqueidentifier, N'$(ConvertUnitId)');
GO

INSERT INTO dbo.MaterialAlias (
    ID, CompanyID, Alias, CanonicalValue, AliasType, Confidence, Source, CreatedDate
)
VALUES (
    CONVERT(uniqueidentifier, N'$(AliasId)'),
    CONVERT(uniqueidentifier, N'$(CdcTestCompanyId)'),
    N'CDC_PROBE_$(RunToken)',
    N'CDC_PROBE_CANONICAL_INSERT',
    N'CDC_PROBE', 1.0, N'CDC_PROBE', SYSUTCDATETIME()
);
GO
UPDATE dbo.MaterialAlias SET CanonicalValue = N'CDC_PROBE_CANONICAL_UPDATE' WHERE ID = CONVERT(uniqueidentifier, N'$(AliasId)');
GO

IF TRY_CONVERT(int, N'$(HoldSeconds)') IS NULL OR CONVERT(int, N'$(HoldSeconds)') < 0 OR CONVERT(int, N'$(HoldSeconds)') > 300
    THROW 51034, 'HoldSeconds must be between 0 and 300.', 1;
DECLARE @hold varchar(8) = CONVERT(varchar(8), DATEADD(second, CONVERT(int, N'$(HoldSeconds)'), CONVERT(datetime, '19000101', 112)), 108);
IF CONVERT(int, N'$(HoldSeconds)') > 0
    WAITFOR DELAY @hold;
GO

DELETE FROM dbo.MaterialAlias WHERE ID = CONVERT(uniqueidentifier, N'$(AliasId)');
GO
DELETE FROM dbo.MaterialGoodsConvertUnit WHERE ID = CONVERT(uniqueidentifier, N'$(ConvertUnitId)');
GO
DELETE FROM dbo.MaterialGoods WHERE ID = CONVERT(uniqueidentifier, N'$(MaterialGoodsId)');
GO
DELETE FROM dbo.Unit WHERE ID = CONVERT(uniqueidentifier, N'$(UnitId)');
GO

IF EXISTS (SELECT 1 FROM dbo.Unit WHERE ID = CONVERT(uniqueidentifier, N'$(UnitId)'))
 OR EXISTS (SELECT 1 FROM dbo.MaterialGoods WHERE ID = CONVERT(uniqueidentifier, N'$(MaterialGoodsId)'))
 OR EXISTS (SELECT 1 FROM dbo.MaterialGoodsConvertUnit WHERE ID = CONVERT(uniqueidentifier, N'$(ConvertUnitId)'))
 OR EXISTS (SELECT 1 FROM dbo.MaterialAlias WHERE ID = CONVERT(uniqueidentifier, N'$(AliasId)'))
    THROW 51033, 'CDC probe cleanup did not remove every generated row.', 1;

SELECT
    N'$(RunToken)' AS RunToken,
    N'$(UnitId)' AS UnitId,
    N'$(MaterialGoodsId)' AS MaterialGoodsId,
    N'$(ConvertUnitId)' AS ConvertUnitId,
    N'$(AliasId)' AS AliasId,
    CAST(1 AS bit) AS CleanupComplete;
GO

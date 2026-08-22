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

IF OBJECT_ID(N'dbo.MaterialAlias', N'U') IS NOT NULL
    DELETE FROM dbo.MaterialAlias WHERE ID = TRY_CONVERT(uniqueidentifier, N'$(AliasId)');
IF OBJECT_ID(N'dbo.MaterialGoodsConvertUnit', N'U') IS NOT NULL
    DELETE FROM dbo.MaterialGoodsConvertUnit WHERE ID = TRY_CONVERT(uniqueidentifier, N'$(ConvertUnitId)');
IF OBJECT_ID(N'dbo.MaterialGoods', N'U') IS NOT NULL
    DELETE FROM dbo.MaterialGoods WHERE ID = TRY_CONVERT(uniqueidentifier, N'$(MaterialGoodsId)');
IF OBJECT_ID(N'dbo.Unit', N'U') IS NOT NULL
    DELETE FROM dbo.Unit WHERE ID = TRY_CONVERT(uniqueidentifier, N'$(UnitId)');
GO

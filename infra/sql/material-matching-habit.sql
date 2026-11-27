-- Run once on each routed business database before enabling habit feedback.
IF OBJECT_ID(N'dbo.MaterialGoodsMappingHistory', N'U') IS NULL
BEGIN
    CREATE TABLE dbo.MaterialGoodsMappingHistory (
        ID uniqueidentifier NOT NULL PRIMARY KEY,
        CompanyID uniqueidentifier NOT NULL,
        UserID nvarchar(64) NULL,
        PartnerTaxCode nvarchar(64) NULL,
        InvoiceID nvarchar(100) NULL,
        ExternalItemID nvarchar(100) NULL,
        RawInput nvarchar(512) NULL,
        NormalizedInput nvarchar(512) NULL,
        MaterialGoodsID uniqueidentifier NULL,
        SelectedRank int NULL,
        WasTop1 bit NULL,
        WasAutoMatched bit NULL,
        RetrievalScore float NULL,
        SemanticScore float NULL,
        LexicalScore float NULL,
        HabitScore float NULL,
        FinalScore float NULL,
        CreatedDate datetime2 NOT NULL
    );
END;

IF COL_LENGTH('dbo.MaterialGoodsMappingHistory', 'FeedbackEventID') IS NULL
    ALTER TABLE dbo.MaterialGoodsMappingHistory ADD FeedbackEventID varchar(64) NULL;
IF COL_LENGTH('dbo.MaterialGoodsMappingHistory', 'ActionType') IS NULL
    ALTER TABLE dbo.MaterialGoodsMappingHistory ADD ActionType varchar(16) NULL;
IF COL_LENGTH('dbo.MaterialGoodsMappingHistory', 'Top1MaterialGoodsID') IS NULL
    ALTER TABLE dbo.MaterialGoodsMappingHistory ADD Top1MaterialGoodsID uniqueidentifier NULL;
IF COL_LENGTH('dbo.MaterialGoodsMappingHistory', 'ProcessedAt') IS NULL
    ALTER TABLE dbo.MaterialGoodsMappingHistory ADD ProcessedAt datetime2 NULL;

IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE object_id = OBJECT_ID('dbo.MaterialGoodsMappingHistory') AND name = 'UX_MGMH_FeedbackEventID')
    CREATE UNIQUE INDEX UX_MGMH_FeedbackEventID ON dbo.MaterialGoodsMappingHistory(FeedbackEventID) WHERE FeedbackEventID IS NOT NULL;
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE object_id = OBJECT_ID('dbo.MaterialGoodsMappingHistory') AND name = 'IX_MGMH_Pending')
    CREATE INDEX IX_MGMH_Pending ON dbo.MaterialGoodsMappingHistory(ProcessedAt, CreatedDate, ID) WHERE FeedbackEventID IS NOT NULL;

IF OBJECT_ID(N'dbo.MaterialGoodsMappingCurrent', N'U') IS NULL
    CREATE TABLE dbo.MaterialGoodsMappingCurrent (
        CompanyID uniqueidentifier NOT NULL,
        InvoiceID nvarchar(100) NOT NULL,
        ExternalItemID nvarchar(100) NOT NULL,
        FeedbackEventID varchar(64) NOT NULL,
        UserID nvarchar(64) NOT NULL,
        QueryKeyVersion int NOT NULL,
        QueryKey varchar(64) NOT NULL,
        MaterialGoodsID uniqueidentifier NULL,
        RejectedMaterialGoodsID uniqueidentifier NULL,
        EventCreatedAt datetime2 NOT NULL,
        CONSTRAINT PK_MGMC PRIMARY KEY (CompanyID, InvoiceID, ExternalItemID)
    );

IF OBJECT_ID(N'dbo.MaterialGoodsMappingMemory', N'U') IS NULL
    CREATE TABLE dbo.MaterialGoodsMappingMemory (
        CompanyID uniqueidentifier NOT NULL,
        UserID nvarchar(64) NOT NULL,
        QueryKeyVersion int NOT NULL,
        QueryKey varchar(64) NOT NULL,
        MaterialGoodsID uniqueidentifier NOT NULL,
        PositiveCount int NOT NULL DEFAULT 0,
        NegativeCount int NOT NULL DEFAULT 0,
        CONSTRAINT PK_MGMM PRIMARY KEY (CompanyID, UserID, QueryKeyVersion, QueryKey, MaterialGoodsID)
    );

IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE object_id = OBJECT_ID('dbo.MaterialGoodsMappingMemory') AND name = 'IX_MGMM_CompanyQuery')
    CREATE INDEX IX_MGMM_CompanyQuery ON dbo.MaterialGoodsMappingMemory(CompanyID, QueryKeyVersion, QueryKey);

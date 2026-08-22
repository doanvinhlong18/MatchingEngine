USE [master];
GO
IF SUSER_ID(N'$(CdcLoginName)') IS NULL
    THROW 51020, 'Dedicated CDC login does not exist. Create it outside this repository and keep its password in a secret store.', 1;
GRANT VIEW SERVER STATE TO [$(CdcLoginName)];
GO

USE [$(DatabaseName)];
GO

IF DATABASE_PRINCIPAL_ID(N'$(CdcUserName)') IS NULL
    EXEC (N'CREATE USER ' + QUOTENAME(N'$(CdcUserName)') + N' FOR LOGIN ' + QUOTENAME(N'$(CdcLoginName)'));
GO

GRANT CONNECT TO [$(CdcUserName)];
GRANT VIEW DATABASE STATE TO [$(CdcUserName)];
GRANT SELECT ON SCHEMA::cdc TO [$(CdcUserName)];
GRANT SELECT ON OBJECT::dbo.MaterialGoods TO [$(CdcUserName)];
GRANT SELECT ON OBJECT::dbo.MaterialGoodsConvertUnit TO [$(CdcUserName)];
GRANT SELECT ON OBJECT::dbo.Unit TO [$(CdcUserName)];
GRANT SELECT ON OBJECT::dbo.MaterialAlias TO [$(CdcUserName)];
GO

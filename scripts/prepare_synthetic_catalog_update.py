"""Create UPDATE/rollback SQL from a frozen synthetic seed; never connects to SQL.

Existing goods IDs and units are preserved. Unmapped test-company goods are deactivated.
"""
import argparse
import json
import re
import uuid
from pathlib import Path

from build_synthetic_company_seed import literal, sha, sql_id, insert_values


def sql_header(summary):
    database_guard = ''
    if summary.get('source_database'):
        database_guard = ('IF DB_NAME() <> ' + literal(summary['source_database'])
                          + " THROW 51000, 'Use the documented TEST source database.', 1;\n")
    target = summary.get('target_company_id')
    target_value = literal(target) if target else 'NULL'
    company_guard = (
        f"IF @TargetCompanyIdApplication<>{literal(target)}\n"
        "    THROW 51000, 'This update is pinned to the explicitly requested company.', 1;\n"
        if target else
        f"IF @TargetCompanyIdApplication='{summary['source_company_id']}'\n"
        "    THROW 51000, 'The original source company is blocked. Use the agreed separate TEST company.', 1;\n"
    )
    return database_guard + f"""-- SYNTHETIC DATA IN AN EXISTING TEST COMPANY. Execute the whole file.
-- Only fill the APPLICATION UUID below. Existing MaterialGoods IDs/units are preserved.
-- Names/codes are updated; unmapped test-company goods are set IsActive=0.
SET NOCOUNT ON;
SET XACT_ABORT ON;
DECLARE @TargetCompanyIdApplication uniqueidentifier = {target_value};
DECLARE @RunId varchar(32) = '{summary['update_run_id']}';
IF @TargetCompanyIdApplication IS NULL OR @TargetCompanyIdApplication='00000000-0000-0000-0000-000000000000'
    THROW 51000, 'Fill the existing TEST company application UUID.', 1;
{company_guard}
DECLARE @s char(36) = CONVERT(char(36), @TargetCompanyIdApplication);
DECLARE @TargetCompanyId uniqueidentifier = CONVERT(uniqueidentifier,
    SUBSTRING(@s,7,2)+SUBSTRING(@s,5,2)+SUBSTRING(@s,3,2)+SUBSTRING(@s,1,2)+'-'
    +SUBSTRING(@s,12,2)+SUBSTRING(@s,10,2)+'-'+SUBSTRING(@s,17,2)+SUBSTRING(@s,15,2)+SUBSTRING(@s,19,18));
"""


def map_export():
    return """
-- Export this result WITH COLUMN HEADERS to material-id-map.csv for the JSON harness.
SELECT @RunId AS run_id, CONVERT(char(36),@TargetCompanyIdApplication) AS company_id_application,
    CONVERT(char(36),b.SeedMaterialGoodsID) AS seed_material_id_db,
    CONVERT(char(36),b.MaterialGoodsID) AS target_material_id_db
FROM thesis_benchmark.MatchingCatalogUpdateBackup b
WHERE b.RunID=@RunId AND b.SeedMaterialGoodsID IS NOT NULL
ORDER BY b.SeedMaterialGoodsID;
"""


def update_sql(catalog, queries, summary):
    goods = [(sql_id(c['id']), sql_id(c['source_material_id']), c['source_code'], c['source_name'],
              c['code'], c['name'], int(c['modified'])) for c in catalog]
    query_rows = [(sql_id(q['id']), q['query'], q['status'], sql_id(q['expected_material_id']),
                   q['group_id'], q['label_origin']) for q in queries]
    staging = """
DROP TABLE IF EXISTS #Queries;
DROP TABLE IF EXISTS #Goods;
DROP TABLE IF EXISTS #Map;
DROP TABLE IF EXISTS #Choices;
CREATE TABLE #Goods (SeedID uniqueidentifier NOT NULL PRIMARY KEY, SourceID uniqueidentifier NOT NULL,
    SourceCode nvarchar(50) COLLATE DATABASE_DEFAULT NOT NULL, SourceName nvarchar(512) COLLATE DATABASE_DEFAULT NOT NULL,
    NextCode nvarchar(50) COLLATE DATABASE_DEFAULT NOT NULL, NextName nvarchar(512) COLLATE DATABASE_DEFAULT NOT NULL, Modified bit NOT NULL);
CREATE TABLE #Queries (ID uniqueidentifier NOT NULL PRIMARY KEY, QueryText nvarchar(512) COLLATE DATABASE_DEFAULT NOT NULL,
    ExpectedStatus varchar(6) COLLATE DATABASE_DEFAULT NOT NULL, ExpectedSeedID uniqueidentifier NULL,
    GroupID char(36) COLLATE DATABASE_DEFAULT NOT NULL, LabelOrigin varchar(80) COLLATE DATABASE_DEFAULT NOT NULL);
CREATE TABLE #Map (SeedID uniqueidentifier NOT NULL PRIMARY KEY, MaterialGoodsID uniqueidentifier NOT NULL UNIQUE);
"""
    staging += insert_values('#Goods', ['SeedID', 'SourceID', 'SourceCode', 'SourceName', 'NextCode', 'NextName', 'Modified'], goods)
    staging += insert_values('#Queries', ['ID', 'QueryText', 'ExpectedStatus', 'ExpectedSeedID', 'GroupID', 'LabelOrigin'], query_rows)
    sql = sql_header(summary) + staging + f"""
BEGIN TRY
BEGIN TRANSACTION;
IF SCHEMA_ID(N'thesis_benchmark') IS NULL EXEC(N'CREATE SCHEMA thesis_benchmark');
IF OBJECT_ID(N'thesis_benchmark.MatchingCatalogUpdateRun', N'U') IS NULL
    CREATE TABLE thesis_benchmark.MatchingCatalogUpdateRun (
        RunID varchar(32) NOT NULL PRIMARY KEY, CompanyID uniqueidentifier NOT NULL,
        CompanyApplicationID uniqueidentifier NOT NULL, State varchar(10) NOT NULL,
        AppliedAtUtc datetime2 NOT NULL, RestoredAtUtc datetime2 NULL,
        CatalogCount int NOT NULL, QueryCount int NOT NULL);
IF OBJECT_ID(N'thesis_benchmark.MatchingCatalogUpdateBackup', N'U') IS NULL
    CREATE TABLE thesis_benchmark.MatchingCatalogUpdateBackup (
        RunID varchar(32) NOT NULL, CompanyID uniqueidentifier NOT NULL,
        MaterialGoodsID uniqueidentifier NOT NULL, SeedMaterialGoodsID uniqueidentifier NULL,
        PreviousCode nvarchar(50) NOT NULL, PreviousName nvarchar(512) NOT NULL, PreviousActive bit NOT NULL,
        AppliedCode nvarchar(50) NULL, AppliedName nvarchar(512) NULL, AppliedActive bit NULL,
        CONSTRAINT PK_ThesisMatchingUpdateBackup PRIMARY KEY(RunID, MaterialGoodsID));
IF OBJECT_ID(N'thesis_benchmark.MatchingCatalogUpdateQuery', N'U') IS NULL
    CREATE TABLE thesis_benchmark.MatchingCatalogUpdateQuery (
        RunID varchar(32) NOT NULL, ID uniqueidentifier NOT NULL, CompanyID uniqueidentifier NOT NULL,
        QueryText nvarchar(512) NOT NULL, ExpectedStatus varchar(6) NOT NULL,
        ExpectedMaterialGoodsID uniqueidentifier NULL, GroupID char(36) NOT NULL,
        LabelOrigin varchar(80) NOT NULL, IsSynthetic bit NOT NULL,
        CONSTRAINT PK_ThesisMatchingUpdateQuery PRIMARY KEY(RunID, ID),
        CONSTRAINT CK_ThesisMatchingUpdateQueryLabel CHECK (
            (ExpectedStatus='SELECT' AND ExpectedMaterialGoodsID IS NOT NULL) OR
            (ExpectedStatus='NONE' AND ExpectedMaterialGoodsID IS NULL)));

IF EXISTS (SELECT 1 FROM thesis_benchmark.MatchingCatalogUpdateRun WHERE RunID=@RunId)
BEGIN
    IF NOT EXISTS (SELECT 1 FROM thesis_benchmark.MatchingCatalogUpdateRun
                   WHERE RunID=@RunId AND CompanyID=@TargetCompanyId AND State='APPLIED')
        THROW 51000, 'Run belongs to another company or was restored. Generate a fresh --run-tag.', 1;
    IF (SELECT COUNT(*) FROM dbo.MaterialGoods WHERE CompanyID=@TargetCompanyId AND IsActive=1)<>{len(catalog)}
        OR EXISTS (SELECT 1 FROM thesis_benchmark.MatchingCatalogUpdateBackup b
                   LEFT JOIN dbo.MaterialGoods m ON m.ID=b.MaterialGoodsID AND m.CompanyID=b.CompanyID
                   WHERE b.RunID=@RunId AND (m.ID IS NULL OR m.IsActive<>b.AppliedActive
                     OR m.MaterialGoodsCode COLLATE Latin1_General_100_BIN2<>b.AppliedCode COLLATE Latin1_General_100_BIN2
                     OR m.MaterialGoodsName COLLATE Latin1_General_100_BIN2<>b.AppliedName COLLATE Latin1_General_100_BIN2))
        OR (SELECT COUNT(*) FROM thesis_benchmark.MatchingCatalogUpdateQuery WHERE RunID=@RunId)<>{len(queries)}
        OR EXISTS (SELECT 1 FROM #Queries q
                   LEFT JOIN thesis_benchmark.MatchingCatalogUpdateQuery x ON x.RunID=@RunId AND x.ID=q.ID
                   LEFT JOIN thesis_benchmark.MatchingCatalogUpdateBackup b
                     ON b.RunID=@RunId AND b.SeedMaterialGoodsID=q.ExpectedSeedID
                   WHERE x.ID IS NULL OR x.CompanyID<>@TargetCompanyId OR x.ExpectedStatus<>q.ExpectedStatus
                     OR x.QueryText COLLATE Latin1_General_100_BIN2<>q.QueryText COLLATE Latin1_General_100_BIN2
                     OR ISNULL(CONVERT(char(36),x.ExpectedMaterialGoodsID),'')<>ISNULL(CONVERT(char(36),b.MaterialGoodsID),''))
        THROW 51000, 'Applied catalog or query labels changed. Do not silently reuse this run.', 1;
    COMMIT;
    SELECT 'ALREADY_UPDATED_UNCHANGED' AS Status, @RunId AS RunID;
    {map_export()}
    RETURN;
END;

-- Map existing rows. A known seed/source ID takes precedence over matching names/codes.
-- Name/code-only ambiguity is rejected; no arbitrary TOP(1) selection.
SELECT g.SeedID, m.ID AS MaterialGoodsID,
    CASE WHEN m.ID=g.SeedID THEN 1 WHEN m.ID=g.SourceID THEN 2 ELSE 3 END AS Priority
INTO #Choices
FROM #Goods g JOIN dbo.MaterialGoods m WITH (UPDLOCK,HOLDLOCK) ON m.CompanyID=@TargetCompanyId
AND (m.ID=g.SeedID OR m.ID=g.SourceID
  OR (m.MaterialGoodsCode COLLATE Latin1_General_100_BIN2=g.SourceCode COLLATE Latin1_General_100_BIN2
      AND m.MaterialGoodsName COLLATE Latin1_General_100_BIN2=g.SourceName COLLATE Latin1_General_100_BIN2)
  OR (m.MaterialGoodsCode COLLATE Latin1_General_100_BIN2=g.NextCode COLLATE Latin1_General_100_BIN2
      AND m.MaterialGoodsName COLLATE Latin1_General_100_BIN2=g.NextName COLLATE Latin1_General_100_BIN2));
IF EXISTS (SELECT 1 FROM #Goods g WHERE NOT EXISTS (SELECT 1 FROM #Choices c WHERE c.SeedID=g.SeedID))
BEGIN
    SELECT g.SeedID AS MissingSeedID,g.SourceCode,g.SourceName FROM #Goods g
    WHERE NOT EXISTS (SELECT 1 FROM #Choices c WHERE c.SeedID=g.SeedID);
    THROW 51000, 'Some required goods are missing. UPDATE cannot create them; no catalog updates were applied.', 1;
END;
IF EXISTS (SELECT c.SeedID FROM #Choices c
           WHERE c.Priority=(SELECT MIN(b.Priority) FROM #Choices b WHERE b.SeedID=c.SeedID)
           GROUP BY c.SeedID HAVING COUNT(*)<>1)
    THROW 51000, 'Ambiguous name/code mapping. Resolve the test catalog mapping before updating.', 1;
INSERT INTO #Map (SeedID, MaterialGoodsID)
SELECT c.SeedID,c.MaterialGoodsID FROM #Choices c
WHERE c.Priority=(SELECT MIN(b.Priority) FROM #Choices b WHERE b.SeedID=c.SeedID);
IF (SELECT COUNT(*) FROM #Map)<>{len(catalog)}
    THROW 51000, 'Incomplete or duplicate identity mapping.', 1;
IF EXISTS (SELECT 1 FROM #Map x JOIN #Goods g ON g.SeedID=x.SeedID
           JOIN dbo.MaterialGoods m ON m.ID=x.MaterialGoodsID
           WHERE NOT ((m.MaterialGoodsCode COLLATE Latin1_General_100_BIN2=g.SourceCode COLLATE Latin1_General_100_BIN2
                       AND m.MaterialGoodsName COLLATE Latin1_General_100_BIN2=g.SourceName COLLATE Latin1_General_100_BIN2)
                   OR (m.MaterialGoodsCode COLLATE Latin1_General_100_BIN2=g.NextCode COLLATE Latin1_General_100_BIN2
                       AND m.MaterialGoodsName COLLATE Latin1_General_100_BIN2=g.NextName COLLATE Latin1_General_100_BIN2)))
    THROW 51000, 'An identified row differs from both the frozen source and proposed variant. Review before overwriting.', 1;
IF EXISTS (SELECT 1 FROM #Goods g JOIN #Map x ON x.SeedID=g.SeedID
           JOIN dbo.MaterialGoods m ON m.CompanyID=@TargetCompanyId AND m.MaterialGoodsCode=g.NextCode
           WHERE m.ID<>x.MaterialGoodsID)
    THROW 51000, 'A proposed code belongs to another row. Resolve this code collision before updating.', 1;

-- Keep every pre-update row/ID for rollback, including extras about to be deactivated.
INSERT INTO thesis_benchmark.MatchingCatalogUpdateBackup
    (RunID, CompanyID, MaterialGoodsID, SeedMaterialGoodsID, PreviousCode, PreviousName, PreviousActive)
SELECT @RunId,@TargetCompanyId,m.ID,x.SeedID,m.MaterialGoodsCode,m.MaterialGoodsName,m.IsActive
FROM dbo.MaterialGoods m WITH (UPDLOCK,HOLDLOCK)
LEFT JOIN #Map x ON x.MaterialGoodsID=m.ID WHERE m.CompanyID=@TargetCompanyId;

UPDATE m SET MaterialGoodsCode=g.NextCode, MaterialGoodsName=g.NextName, IsActive=1
FROM dbo.MaterialGoods m JOIN #Map x ON x.MaterialGoodsID=m.ID JOIN #Goods g ON g.SeedID=x.SeedID
WHERE m.CompanyID=@TargetCompanyId AND (m.IsActive<>1
  OR m.MaterialGoodsCode COLLATE Latin1_General_100_BIN2<>g.NextCode COLLATE Latin1_General_100_BIN2
  OR m.MaterialGoodsName COLLATE Latin1_General_100_BIN2<>g.NextName COLLATE Latin1_General_100_BIN2);
DECLARE @UpdatedRows int=@@ROWCOUNT;
UPDATE m SET IsActive=0 FROM dbo.MaterialGoods m
WHERE m.CompanyID=@TargetCompanyId AND m.IsActive=1
AND NOT EXISTS (SELECT 1 FROM #Map x WHERE x.MaterialGoodsID=m.ID);
DECLARE @DeactivatedExtras int=@@ROWCOUNT;
UPDATE b SET AppliedCode=m.MaterialGoodsCode,AppliedName=m.MaterialGoodsName,AppliedActive=m.IsActive
FROM thesis_benchmark.MatchingCatalogUpdateBackup b JOIN dbo.MaterialGoods m ON m.ID=b.MaterialGoodsID
WHERE b.RunID=@RunId AND b.CompanyID=@TargetCompanyId;

-- SELECT labels refer to the existing IDs, never the seed IDs if those differ.
INSERT INTO thesis_benchmark.MatchingCatalogUpdateQuery
    (RunID,ID,CompanyID,QueryText,ExpectedStatus,ExpectedMaterialGoodsID,GroupID,LabelOrigin,IsSynthetic)
SELECT @RunId,q.ID,@TargetCompanyId,q.QueryText,q.ExpectedStatus,x.MaterialGoodsID,q.GroupID,q.LabelOrigin,1
FROM #Queries q LEFT JOIN #Map x ON x.SeedID=q.ExpectedSeedID;
IF (SELECT COUNT(*) FROM dbo.MaterialGoods WHERE CompanyID=@TargetCompanyId AND IsActive=1)<>{len(catalog)}
    OR EXISTS (SELECT 1 FROM dbo.MaterialGoods m WHERE m.CompanyID=@TargetCompanyId AND m.IsActive=1
               AND NOT EXISTS (SELECT 1 FROM #Map x WHERE x.MaterialGoodsID=m.ID))
    THROW 51000, 'Active catalog differs from the proposed set; transaction rolled back.', 1;
INSERT INTO thesis_benchmark.MatchingCatalogUpdateRun
    (RunID,CompanyID,CompanyApplicationID,State,AppliedAtUtc,CatalogCount,QueryCount)
VALUES (@RunId,@TargetCompanyId,@TargetCompanyIdApplication,'APPLIED',SYSUTCDATETIME(),{len(catalog)},{len(queries)});
COMMIT;
SELECT @RunId AS RunID,@TargetCompanyIdApplication AS CompanyApplicationID,
    @UpdatedRows AS UpdatedRows,@DeactivatedExtras AS DeactivatedExtras,
    {len(catalog)} AS ActiveCatalog,{summary['catalog_names_modified']} AS ProposedModifiedNames,
    {summary['positive_queries']} AS SelectQueries,{summary['negative_queries']} AS NoneQueries;
{map_export()}
END TRY
BEGIN CATCH
    IF @@TRANCOUNT>0 ROLLBACK;
    THROW;
END CATCH;
"""
    return sql


def rollback_sql(summary):
    return sql_header(summary) + """
-- Roll back only this run; do not overwrite subsequent name/code/activity edits.
IF OBJECT_ID(N'thesis_benchmark.MatchingCatalogUpdateRun',N'U') IS NULL
    THROW 51000, 'No update history exists.', 1;
BEGIN TRY
BEGIN TRANSACTION;
IF NOT EXISTS (SELECT 1 FROM thesis_benchmark.MatchingCatalogUpdateRun WITH(UPDLOCK,HOLDLOCK)
               WHERE RunID=@RunId AND CompanyID=@TargetCompanyId AND State='APPLIED')
    THROW 51000, 'This update is not APPLIED in the requested company.', 1;
IF EXISTS (SELECT 1 FROM thesis_benchmark.MatchingCatalogUpdateBackup b
           LEFT JOIN dbo.MaterialGoods m WITH(UPDLOCK,HOLDLOCK) ON m.ID=b.MaterialGoodsID AND m.CompanyID=b.CompanyID
           WHERE b.RunID=@RunId AND (m.ID IS NULL OR m.IsActive<>b.AppliedActive
             OR m.MaterialGoodsCode COLLATE Latin1_General_100_BIN2<>b.AppliedCode COLLATE Latin1_General_100_BIN2
             OR m.MaterialGoodsName COLLATE Latin1_General_100_BIN2<>b.AppliedName COLLATE Latin1_General_100_BIN2))
    THROW 51000, 'Goods changed after this run. Review before restoring; no fields were overwritten.', 1;
IF EXISTS (SELECT 1 FROM dbo.MaterialGoods m JOIN thesis_benchmark.MatchingCatalogUpdateBackup b
            ON b.RunID=@RunId AND m.CompanyID=@TargetCompanyId AND m.MaterialGoodsCode=b.PreviousCode
            WHERE m.ID<>b.MaterialGoodsID
              AND NOT EXISTS (SELECT 1 FROM thesis_benchmark.MatchingCatalogUpdateBackup ownRow
                              WHERE ownRow.RunID=@RunId AND ownRow.MaterialGoodsID=m.ID))
    THROW 51000, 'A later row reuses a previous code. Resolve the conflict before rollback.', 1;
UPDATE m SET MaterialGoodsCode=b.PreviousCode,MaterialGoodsName=b.PreviousName,IsActive=b.PreviousActive
FROM dbo.MaterialGoods m JOIN thesis_benchmark.MatchingCatalogUpdateBackup b ON b.MaterialGoodsID=m.ID
WHERE b.RunID=@RunId AND b.CompanyID=@TargetCompanyId AND m.CompanyID=@TargetCompanyId;
DECLARE @RestoredRows int=@@ROWCOUNT;
UPDATE thesis_benchmark.MatchingCatalogUpdateRun SET State='RESTORED',RestoredAtUtc=SYSUTCDATETIME()
WHERE RunID=@RunId AND CompanyID=@TargetCompanyId;
COMMIT;
SELECT @RunId AS RunID,'RESTORED' AS Status,@RestoredRows AS RestoredRows;
END TRY
BEGIN CATCH
    IF @@TRANCOUNT>0 ROLLBACK;
    THROW;
END CATCH;
"""


def prepare(source, output, run_tag='upd1', target_company_id=None):
    if not re.fullmatch(r'[A-Za-z0-9_-]{1,8}', run_tag):
        raise ValueError('Run tag must be 1..8 letters, digits, underscore or hyphen')
    manifest = json.loads((source / 'manifest.json').read_text(encoding='utf-8'))
    for filename, checksum in manifest['files'].items():
        if sha(source / filename) != checksum and filename != 'insert-test-company.sql':
            raise ValueError('Frozen synthetic dataset checksum mismatch: ' + filename)
    catalog = json.loads((source / 'catalog.json').read_text(encoding='utf-8'))
    queries = json.loads((source / 'queries.json').read_text(encoding='utf-8'))
    summary = json.loads((source / 'summary.json').read_text(encoding='utf-8'))
    summary.update(sql_mode='update_existing',update_run_id=summary['run_id']+'-'+run_tag,
                   source_seed_manifest_sha256=sha(source / 'manifest.json'),
                   materialize_requires_id_map=True)
    if target_company_id is not None:
        target_company_id = str(uuid.UUID(target_company_id))
        if target_company_id == str(uuid.UUID(int=0)):
            raise ValueError('Target company must not be empty')
        summary['target_company_id'] = target_company_id
        summary['source_company_update_explicit'] = target_company_id == summary['source_company_id']
    if len(summary['update_run_id'])>32:
        raise ValueError('Run ID exceeds the SQL column length')
    output.mkdir(parents=True,exist_ok=False)
    for name in ('catalog.json','units.json','queries.json','catalog-preview.csv','queries-preview.csv','no-match-review.csv'):
        (output/name).write_bytes((source/name).read_bytes())
    (output/'summary.json').write_text(json.dumps(summary,ensure_ascii=False,indent=2),encoding='utf-8')
    (output/'update-test-company.sql').write_text(update_sql(catalog,queries,summary),encoding='utf-8-sig')
    (output/'rollback-test-company.sql').write_text(rollback_sql(summary),encoding='utf-8-sig')
    (output/'README.md').write_text(
        '# Cập nhật catalog mô phỏng, giữ nguyên ID VTHH\n\n'
        f"Catalog đích: {len(catalog)} mục; đổi tên/mã quản lý {summary['catalog_names_modified']} mục, "
        f"giữ nguyên {len(catalog)-summary['catalog_names_modified']} mục. SELECT/NONE: "
        f"{summary['positive_queries']}/{summary['negative_queries']}. Đây vẫn là dữ liệu mô phỏng.\n\n"
        'Mở `update-test-company.sql`, điền `@TargetCompanyIdApplication` bằng UUID ứng dụng của công ty '
        'test riêng đã có catalog, rồi chạy toàn bộ file trong database ghi ở đầu script. Không chạy file '
        'INSERT cũ nữa. Không kết nối hoặc cập nhật database bằng trình sinh file này.\n\n'
        'Script ánh xạ theo ID đã biết trước; nếu không có thì dùng cặp tên/mã nguồn hoặc tên/mã biến thể '
        'khớp chính xác. Thiếu mục hoặc ánh xạ mơ hồ sẽ dừng trước UPDATE; không tự tạo VTHH bổ sung. '
        'Nếu công ty test chưa có đủ catalog tương ứng thì phải chuẩn bị bản sao trước.\n\n'
        'Các VTHH ánh xạ được giữ nguyên ID và đơn vị. Chỉ sửa tên/mã khi cần; VTHH dư trong công ty test '
        'được đặt `IsActive=0`, không xóa ID hoặc chứng từ. Mọi thay đổi nằm trong transaction. '
        'Bản trước và sau được lưu ở `thesis_benchmark.MatchingCatalogUpdateBackup`. '
        'Nhãn ở `MatchingCatalogUpdateQuery` dùng đúng ID thực tế trong công ty.\n\n'
        'Lưu kết quả ID-map cuối script thành CSV có tiêu đề cột. Tạo query JSON bằng:\n\n'
        '```powershell\npython -X utf8 scripts/build_synthetic_company_seed.py materialize '
        '--dataset <thu-muc-update> --company-id <APPLICATION-UUID> --id-map <material-id-map.csv> '
        '--output <queries-moi.json>\n```\n\n'
        'Sau UPDATE phải reindex công ty test vào index mới để loại tài liệu cũ khỏi Elasticsearch; '
        'UPDATE SQL không tự xóa các tài liệu đã được index. Read alias phải trỏ vào đúng index mới '
        'trước khi đo. Chưa có số đo mới và chưa gọi mmBERT.\n\n'
        'Muốn hoàn tác, điền cùng CompanyID trong `rollback-test-company.sql` rồi chạy. '
        'Nếu các trường đã bị chỉnh sau lượt cập nhật, rollback dừng để tránh ghi đè. '
        'Sau hoàn tác cũng cần reindex mới trước khi dùng lại hệ thống. Không ghi đè dữ liệu gốc hoặc '
        'gọi kết quả bộ mô phỏng là kết quả đo trên hóa đơn thật.\n',encoding='utf-8')
    files={p.name:sha(p) for p in sorted(output.iterdir()) if p.is_file()}
    (output/'manifest.json').write_text(json.dumps({'builder_sha256':sha(Path(__file__)),'files':files},indent=2),encoding='utf-8')
    print(json.dumps({'output':str(output),'update_run_id':summary['update_run_id'],
                      'catalog':len(catalog),'proposed_modified':summary['catalog_names_modified'],
                      'positive_queries':summary['positive_queries'],'negative_queries':summary['negative_queries'],
                      'sql_executed':False}))


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--seed-dataset',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--run-tag',default='upd1')
    parser.add_argument('--target-company-id',help='Pin SQL to an explicitly requested existing company, including the source when instructed')
    args=parser.parse_args()
    prepare(args.seed_dataset,args.output,args.run_tag,args.target_company_id)


if __name__=='__main__':
    main()

"""Generate (never execute) a scoped synthetic catalog supplement from frozen history.

History proves demand, not a business gold label. Added identities are synthetic.
"""
import argparse
import csv
import json
import random
import re
import uuid
from pathlib import Path

from build_synthetic_company_seed import fold, normal, protected, sha, sql_id, literal, insert_values

COMPANY = '47806828-dd34-4a14-877c-f0e80b680294'
COMPANY_DB = sql_id(COMPANY)
NS = uuid.UUID('6a7ae674-cce3-4518-8cc2-dd615067da45')


def make(root, seed_dataset):
    queries = json.loads((root/'queries-with-units.json').read_text(encoding='utf-8'))
    catalog = json.loads((root/'catalog-before.json').read_text(encoding='utf-8'))
    seed = json.loads((seed_dataset/'catalog.json').read_text(encoding='utf-8'))
    old_by_id = {sql_id(c['source_material_id']):c for c in seed}
    existing = {}
    for c in catalog:
        for name in [c['name'],old_by_id.get(c['id_db'],{}).get('source_name','')]:
            if name:existing.setdefault(normal(name),set()).add(c['id_db'])
    rng=random.Random(20261217)
    eligible=[q for q in queries if not normal(q['query']).startswith('hóa đơn thay thế')]
    changed=set(rng.sample(sorted(q['query'] for q in eligible),round(.7*len(eligible))))
    run='hist-'+sha(root/'history.jsonl')[:16]
    rows=[]
    for i,q in enumerate(eligible,1):
        name=q['query'];choices=existing.get(normal(name),set())
        if len(choices)>1:raise ValueError('Ambiguous pre-existing identity: '+name)
        units=q['invoice_unit_counts']
        if not units or len(units)>1:raise ValueError('Missing/ambiguous invoice unit: '+name)
        unit=next(iter(units))
        internal=name
        if name in changed:
            for old,new in [('phuộc','Giảm xóc'),('Phớt','Phốt'),('BẠC ĐẠN','Vòng bi'),('ron ','Gioăng '),('má bu ly','Má puly')]:
                internal=re.sub(re.escape(old),lambda m:new,internal,flags=re.I)
            if normal(internal)==normal(name):internal=fold(name)
            if normal(internal)==normal(name):internal='VTHH '+name
        if protected(internal)!=protected(name):raise ValueError('Numeric identity changed: '+name)
        new=not choices
        target=next(iter(choices)) if choices else sql_id(str(uuid.uuid5(NS,normal(name))))
        rows.append({'query':name,'material_id_db':target,'material_id':sql_id(target),
                     'internal_name':internal,'unit':unit,'is_new':new,'code':f'DAH-{i:04d}',
                     'query_id':str(uuid.uuid5(NS,'query|'+normal(name))),
                     'label_origin':'constructed_history_synthetic_identity',
                     'last_history_timestamp':q['last_timestamp']})
    def csvwrite(path,data):
        with path.open('w',encoding='utf-8-sig',newline='') as f:
            w=csv.DictWriter(f,fieldnames=list(data[0]));w.writeheader();w.writerows(data)
    (root/'supplement.json').write_text(json.dumps(rows,ensure_ascii=False,indent=2),encoding='utf-8')
    csvwrite(root/'supplement-review.csv',rows)
    sql=f"""-- Explicitly synthetic history-derived supplement; not historical correctness labels.
SET NOCOUNT ON; SET XACT_ABORT ON;
IF DB_NAME()<>'EB133_GR1' THROW 51000,'Wrong database.',1;
DECLARE @Company uniqueidentifier='{COMPANY_DB}';
DECLARE @Run varchar(32)='{run}';
CREATE TABLE #S(ID uniqueidentifier PRIMARY KEY, Code nvarchar(50) COLLATE DATABASE_DEFAULT,
 Name nvarchar(512) COLLATE DATABASE_DEFAULT,UnitName nvarchar(50) COLLATE DATABASE_DEFAULT,
 QueryText nvarchar(512) COLLATE DATABASE_DEFAULT,IsNew bit);
"""
    sql+=insert_values('#S',['ID','Code','Name','UnitName','QueryText','IsNew'],[
        (r['material_id_db'],r['code'],r['internal_name'],r['unit'],r['query'],int(r['is_new'])) for r in rows])
    sql+="""
BEGIN TRY
BEGIN TRANSACTION;
IF SCHEMA_ID('thesis_benchmark') IS NULL EXEC('CREATE SCHEMA thesis_benchmark');
IF OBJECT_ID('thesis_benchmark.HistoryCatalogSupplement','U') IS NULL
 CREATE TABLE thesis_benchmark.HistoryCatalogSupplement (
 RunID varchar(32) NOT NULL,CompanyID uniqueidentifier NOT NULL,MaterialGoodsID uniqueidentifier NOT NULL,
 QueryText nvarchar(512) NOT NULL,Added bit NOT NULL,IsSynthetic bit NOT NULL,CreatedAtUtc datetime2 NOT NULL,
 CONSTRAINT PK_HistoryCatalogSupplement PRIMARY KEY(RunID,MaterialGoodsID));
IF EXISTS(SELECT 1 FROM #S s JOIN dbo.MaterialGoods m ON m.ID=s.ID WHERE m.CompanyID<>@Company)
 THROW 51000,'Cross-company identity collision.',1;
IF EXISTS(SELECT 1 FROM #S s JOIN dbo.MaterialGoods m ON m.ID=s.ID
 WHERE s.IsNew=1 AND (m.MaterialGoodsName COLLATE Latin1_General_100_BIN2<>s.Name COLLATE Latin1_General_100_BIN2
 OR m.MaterialGoodsCode<>s.Code OR m.IsActive<>1))
 THROW 51000,'Existing proposed identity has different content.',1;
IF EXISTS(SELECT 1 FROM #S s JOIN dbo.MaterialGoods m ON m.CompanyID=@Company AND m.MaterialGoodsCode=s.Code
 WHERE s.IsNew=1 AND m.ID<>s.ID) THROW 51000,'Code collision.',1;
INSERT INTO dbo.Unit(ID,CompanyID,UnitName,IsActive)
SELECT NEWID(),@Company,s.UnitName,1 FROM (SELECT DISTINCT UnitName FROM #S WHERE IsNew=1) s
WHERE NOT EXISTS(SELECT 1 FROM dbo.Unit u WITH(UPDLOCK,HOLDLOCK) WHERE u.CompanyID=@Company AND u.UnitName=s.UnitName);
INSERT INTO dbo.MaterialGoods(ID,CompanyID,MaterialGoodsCode,MaterialGoodsName,UnitID,MaterialGoodsType,IsActive,IsSecurity)
SELECT s.ID,@Company,s.Code,s.Name,u.ID,0,1,0 FROM #S s
CROSS APPLY(SELECT TOP(1) ID FROM dbo.Unit u WHERE u.CompanyID=@Company AND u.UnitName=s.UnitName ORDER BY ID)u
WHERE s.IsNew=1 AND NOT EXISTS(SELECT 1 FROM dbo.MaterialGoods m WITH(UPDLOCK,HOLDLOCK) WHERE m.ID=s.ID);
DECLARE @Inserted int=@@ROWCOUNT;
IF EXISTS(SELECT 1 FROM #S s LEFT JOIN dbo.MaterialGoods m ON m.ID=s.ID AND m.CompanyID=@Company AND m.IsActive=1
 WHERE m.ID IS NULL) THROW 51000,'Some history identities are still missing.',1;
INSERT INTO thesis_benchmark.HistoryCatalogSupplement(RunID,CompanyID,MaterialGoodsID,QueryText,Added,IsSynthetic,CreatedAtUtc)
SELECT @Run,@Company,s.ID,s.QueryText,s.IsNew,1,SYSUTCDATETIME() FROM #S s
WHERE NOT EXISTS(SELECT 1 FROM thesis_benchmark.HistoryCatalogSupplement b WHERE b.RunID=@Run AND b.MaterialGoodsID=s.ID);
COMMIT;
SELECT @Run AS RunID,@Inserted AS InsertedGoods,
 (SELECT COUNT(*) FROM #S) AS CoveredHistoryQueries,
 (SELECT COUNT(*) FROM dbo.MaterialGoods WHERE CompanyID=@Company AND IsActive=1) AS ActiveCatalog;
END TRY BEGIN CATCH IF @@TRANCOUNT>0 ROLLBACK; THROW; END CATCH;
"""
    (root/'insert-supplement.sql').write_text(sql,encoding='utf-8-sig')
    requests=[{'queryId':r['query_id'],'rawDescription':r['query'],'sourceId':'eb99-gr1','companyId':COMPANY,
               'expectedMaterialGoodsIds':[r['material_id']],'expectedStatus':'SELECT','synthetic':True,
               'groupId':r['material_id'],'labelOrigin':r['label_origin']} for r in rows]
    (root/'supplement-queries.json').write_text(json.dumps(requests,ensure_ascii=False,indent=2),encoding='utf-8')
    summary={'run_id':run,'history_unique_queries':len(queries),'product_queries':len(rows),
             'existing_identities':sum(not r['is_new'] for r in rows),'new_identities':sum(r['is_new'] for r in rows),
             'excluded_non_product':len(queries)-len(rows),'history_sha256':sha(root/'history.jsonl'),
             'synthetic':True,'sql_executed':False,'accuracy':None}
    (root/'summary.json').write_text(json.dumps(summary,indent=2),encoding='utf-8')
    print(json.dumps(summary))


if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--root',type=Path,required=True);p.add_argument('--seed-dataset',type=Path,required=True)
    a=p.parse_args();make(a.root,a.seed_dataset)

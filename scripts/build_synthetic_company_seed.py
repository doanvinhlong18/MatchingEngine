"""Prepare a separate, explicitly synthetic company catalog and balanced query set.

Only files are written. No database operations, model calls or measured results.
"""
import argparse
import csv
import hashlib
import json
import math
import random
import re
import unicodedata
import uuid
from collections import Counter
from pathlib import Path

NAMESPACE = uuid.UUID('650ea100-17af-478b-801f-c47b77bf3aa5')
MODEL_TOKEN = re.compile(r'(?<![A-Za-z0-9])([A-Za-z0-9]+(?:[-/][A-Za-z0-9]+)*)(?![A-Za-z0-9])')
FAMILY = re.compile(r'\b(?:but|viet|giay|nhan|thuoc ke|dao roc|gom|bia|keo dan|son|may|o cam|cong tac|thiet bi|do choi|chat tram|chat chong|bac dan|vong bi|bugi)\b')
ABBREVIATIONS = [
    ('dung dịch', 'DD'), ('bút bi', 'viết bi'), ('bút chì', 'viết chì'),
    ('hộp', 'H.'), ('viên', 'v'), ('chai', 'ch.'), ('ống', 'ống'),
    ('màu xanh', 'xanh'), ('màu đỏ', 'đỏ'), ('màu đen', 'đen'),
    ('chống thấm', 'ch.thấm'), ('phụ gia', 'PG'), ('thành phẩm', 'TP'),
]


def fold(text):
    text = unicodedata.normalize('NFD', text.casefold()).replace('đ', 'd')
    return ''.join(c for c in text if unicodedata.category(c) != 'Mn')


def normal(text):
    return ' '.join(unicodedata.normalize('NFC', text).casefold().split())


def protected(text):
    """All number-bearing tokens, including dosage, size, model and package counts."""
    return Counter(t for t in re.findall(r'[a-z0-9]+(?:[-/.,][a-z0-9]+)*', fold(text)) if any(c.isdigit() for c in t))


def sql_id(application_uuid):
    return str(uuid.UUID(bytes=uuid.UUID(application_uuid).bytes_le)) if application_uuid else None


def stable_id(run, kind, key):
    return str(uuid.uuid5(NAMESPACE, '|'.join([run, kind, key])))


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def utf16_length(text):
    return len(text.encode('utf-16-le')) // 2


def name_variants(name):
    short = unicodedata.normalize('NFC', name)
    for old, new in ABBREVIATIONS:
        short = re.sub(r'(?<!\w)' + re.escape(old) + r'(?!\w)', new, short, flags=re.I)
    words = name.split()
    rotated = (' '.join(words[1:]) + ' | ' + words[0]) if len(words) > 1 else name
    options = [('abbreviation', short), ('unaccented', fold(name)),
               ('abbreviation_unaccented', fold(short)), ('descriptor_order', rotated)]
    result, seen = [], {normal(name)}
    for method, text in options:
        if normal(text) in seen or utf16_length(text) > 512 or protected(text) != protected(name):
            continue
        seen.add(normal(text))
        result.append((method, text))
    return result


def model_codes(name):
    """Conservative manufacturer/model codes in named equipment/stationery families.

    Deliberately excludes transport routes, doses, packaging and arbitrary business SKUs.
    """
    text = fold(name).replace('_', ' ')
    if not FAMILY.search(text) or re.search(r'\b(?:van chuyen|tram xd|tu kho)\b', text):
        return []
    codes = []
    for match in MODEL_TOKEN.finditer(name):
        token = match.group()
        # No partial matches from Vietnamese words or decimal amounts.
        if (match.start() and (name[match.start() - 1].isalpha() or name[match.start() - 1] == '.')):
            continue
        if match.end() < len(name) and (name[match.end()].isalpha() or name[match.end()] == '.'):
            continue
        if not re.fullmatch(r'[A-Za-z]{1,6}(?:[-/][A-Za-z]{1,6})?[-/]?\d+[A-Za-z0-9]*(?:[-/][A-Za-z0-9]+)*', token):
            continue
        prefix = re.match(r'[A-Za-z]+', token).group()
        if not prefix.isupper():
            continue
        if not 3 <= len(token) <= 24 or re.search(r'(?i)(?:mg|ml|mcg|kg|cc|mm|cm|gr|mah|hz)$', token):
            continue
        if prefix.upper() in {'H', 'V', 'T', 'B', 'PN', 'E', 'M', 'X', 'W', 'MA', 'A'}:
            continue
        codes.append(token)
    return sorted(set(codes))


def changed_codes(code, rng):
    possibilities = []
    for index, character in enumerate(code):
        if character.isdigit():
            for replacement in '0123456789':
                if replacement != character:
                    possibilities.append(code[:index] + replacement + code[index + 1:])
    rng.shuffle(possibilities)
    return possibilities


def make_seed(dataset, seed=20261217, ratio=.7):
    manifest = json.loads((dataset / 'manifest.json').read_text(encoding='utf-8'))
    for filename, checksum in manifest['files'].items():
        if sha(dataset / filename) != checksum:
            raise ValueError('Historical source checksum mismatch: ' + filename)
    original = json.loads((dataset / 'catalog.json').read_text(encoding='utf-8'))
    source_summary = json.loads((dataset / 'summary.json').read_text(encoding='utf-8'))
    source_database = None
    raw_path = dataset.parent / 'source-snapshot.json'
    if raw_path.exists():
        if sha(raw_path) != manifest['source_snapshot_sha256']:
            raise ValueError('Raw source snapshot checksum mismatch')
        source_database = json.loads(raw_path.read_text(encoding='utf-8-sig'))['database']
    inputs = json.loads((dataset / 'queries.json').read_text(encoding='utf-8'))
    # Unverified non-identical historical descriptions are NOT turned into positive labels.
    positives = [q for q in inputs if q['exactTargetName']]
    original = sorted((c for c in original if c['active']), key=lambda c: c['material_id'])
    canonical_counts = Counter(re.sub('[^a-z0-9]', '', fold(c['name'])) for c in original)
    ambiguous_ids = {c['material_id'] for c in original
                     if canonical_counts[re.sub('[^a-z0-9]', '', fold(c['name']))] > 1}
    excluded_ambiguous = sum(q['expectedMaterialGoodsIds'][0] in ambiguous_ids for q in positives)
    positives = [q for q in positives if q['expectedMaterialGoodsIds'][0] not in ambiguous_ids]
    if not original or not positives:
        raise ValueError('Need active catalog and exact-name historical pairs')
    if not 0 <= ratio <= 1:
        raise ValueError('Modification ratio must be within [0,1]')
    rng = random.Random(seed)
    run = 'syn-' + hashlib.sha256((manifest['source_snapshot_sha256'] + '|' + str(seed) + '|' + str(ratio) + '|v1').encode()).hexdigest()[:16]
    wanted = int(math.floor(len(original) * ratio + .5))
    variants = {c['material_id']: name_variants(c['name']) for c in original}
    eligible = [c['material_id'] for c in original if variants[c['material_id']]]
    if len(eligible) < wanted:
        raise ValueError('Not enough identity-preserving name variants; do not fall back to changing identity')
    positive_ids = {q['expectedMaterialGoodsIds'][0] for q in positives}
    positive_eligible = [x for x in eligible if x in positive_ids]
    other_eligible = [x for x in eligible if x not in positive_ids]
    rng.shuffle(positive_eligible)
    rng.shuffle(other_eligible)
    positive_wanted = min(len(positive_eligible), int(math.floor(len(positive_ids) * ratio + .5)))
    chosen = set(positive_eligible[:positive_wanted])
    remaining = [x for x in other_eligible + positive_eligible[positive_wanted:] if x not in chosen]
    chosen.update(remaining[:wanted - len(chosen)])
    catalog, units = [], {}
    for i, item in enumerate(original, 1):
        method, name = rng.choice(variants[item['material_id']]) if item['material_id'] in chosen else ('unchanged', item['name'])
        unit_key = normal(item.get('unit') or '')
        unit_id = None
        if unit_key:
            unit_id = stable_id(run, 'unit', unit_key)
            units.setdefault(unit_id, {'id': unit_id, 'name': item['unit']})
        entry = {
            'id': stable_id(run, 'material', item['material_id']), 'source_material_id': item['material_id'],
            'source_name': item['name'], 'name': name,
            'source_code': item['code'],
            'code': ('DA-' + run[4:10].upper() + '-' + str(i).zfill(5)) if method != 'unchanged' else item['code'],
            'unit_id': unit_id, 'unit': item.get('unit'), 'modified': method != 'unchanged', 'method': method,
        }
        if utf16_length(entry['code']) > 50 or utf16_length(entry['name']) > 512:
            raise ValueError('SQL column length exceeded')
        if protected(name) != protected(item['name']):
            raise ValueError('An identity-bearing token changed in a positive catalog variant')
        catalog.append(entry)
    by_source = {c['source_material_id']: c for c in catalog}
    queries = []
    for query in sorted(positives, key=lambda q: q['queryId']):
        target = by_source[query['expectedMaterialGoodsIds'][0]]
        if normal(query['rawDescription']) != normal(target['source_name']):
            raise ValueError('Historical positive does not have the expected exact-name identity')
        queries.append({
            'id': stable_id(run, 'query-positive', query['queryId']), 'status': 'SELECT',
            'query': query['rawDescription'], 'expected_material_id': target['id'],
            'source_query_id': query['queryId'], 'source_material_id': target['source_material_id'],
            'group_id': target['source_material_id'], 'line_count': query['lineCount'],
            'label_origin': 'synthetic_cloned_identity_from_exact_name_pair',
            'negative_from_model': None, 'negative_to_model': None,
            'review_status': 'CONSTRUCTED_NOT_INDEPENDENTLY_REVIEWED',
        })
    # Build NONE as new, different model identities. Never change only MaterialGoodsCode.
    # Check both original and transformed descriptions so no real catalog model is reused.
    model_space = '\n'.join(fold(c['source_name']) + '\n' + fold(c['name']) for c in catalog)
    compact_names = [re.sub('[^a-z0-9]', '', fold(c[field])) for c in catalog for field in ('source_name', 'name')]
    parent_generators = []
    for item in catalog:
        codes = model_codes(item['source_name'])
        # A second code may be an alias of the first. Do not create contradictory aliases.
        if len(codes) != 1:
            continue
        for code in codes:
            possibilities = []
            for new in changed_codes(code, rng):
                compact = re.sub('[^a-z0-9]', '', fold(new))
                if fold(new) in model_space or any(compact in name for name in compact_names):
                    continue
                pattern = r'(?<![A-Za-z0-9])' + re.escape(code) + r'(?![A-Za-z0-9])'
                text = re.sub(pattern, lambda _: new, item['source_name'])
                if text == item['source_name']:
                    continue
                possibilities.append((code, new, text))
            if possibilities:
                parent_generators.append((item, iter(possibilities)))
    rng.shuffle(parent_generators)
    expected_count = len(queries)
    used = {normal(q['query']) for q in queries} | {normal(c['name']) for c in catalog}
    negative_count = 0
    parent_counts = Counter()
    while negative_count < expected_count:
        progress = False
        for item, generator in parent_generators:
            while True:
                candidate = next(generator, None)
                if candidate is None:
                    break
                old, new, text = candidate
                if normal(text) in used:
                    continue
                used.add(normal(text))
                progress = True
                parent_counts[item['source_material_id']] += 1
                queries.append({
                    'id': stable_id(run, 'query-negative', text), 'status': 'NONE', 'query': text,
                    'expected_material_id': None, 'source_query_id': None,
                    'source_material_id': item['source_material_id'], 'group_id': item['source_material_id'],
                    'line_count': 1, 'label_origin': 'synthetic_new_model_absent_from_seed_catalog',
                    'negative_from_model': old, 'negative_to_model': new,
                    'review_status': 'CONSTRUCTED_NOT_INDEPENDENTLY_REVIEWED',
                })
                negative_count += 1
                break
            if negative_count == expected_count:
                break
        if not progress:
            raise ValueError('Insufficient safe model variants for balanced negatives')
    rng.shuffle(queries)
    summary = {
        'schema_version': 'synthetic-company-seed.v1', 'run_id': run, 'synthetic': True,
        'source_id': source_summary['source_id'], 'source_company_id': source_summary['company_id'],
        'source_database': source_database,
        'seed': seed, 'catalog_count': len(catalog), 'catalog_names_modified': len(chosen),
        'catalog_modification_rate': len(chosen) / len(catalog),
        'positive_queries': expected_count, 'negative_queries': negative_count, 'query_count': len(queries),
        'positive_targets_modified': sum(c['modified'] for c in catalog if c['source_material_id'] in positive_ids),
        'negative_parent_products': len(parent_counts), 'negative_max_per_parent': max(parent_counts.values(), default=0),
        'name_methods': dict(Counter(c['method'] for c in catalog)),
        'historical_nonidentical_queries_excluded': sum(not q['exactTargetName'] for q in inputs),
        'ambiguous_exact_name_queries_excluded': excluded_ambiguous,
        'source_manifest_sha256': sha(dataset / 'manifest.json'),
        'labels': 'Constructed synthetic identities; review before using as an adjudicated benchmark.',
        'negative_rule': 'One digit of an explicit model code in a product name changes; the new model occurs nowhere in the seed catalog.',
        'split_rule': 'Keep descendants of group_id together; also review equivalent aliases/model families before splitting.',
        'measured_accuracy': None, 'inference_performed': False,
    }
    return catalog, list(units.values()), queries, summary


def literal(value):
    if value is None:
        return 'NULL'
    if '\0' in str(value):
        raise ValueError('NUL in SQL literal')
    return "N'" + str(value).replace("'", "''") + "'"


def insert_values(table, columns, rows):
    parts = []
    for offset in range(0, len(rows), 400):
        values = ['(' + ', '.join(literal(value) for value in row) + ')' for row in rows[offset:offset + 400]]
        parts.append('INSERT INTO ' + table + ' (' + ', '.join(columns) + ') VALUES\n' + ',\n'.join(values) + ';\n')
    return '\n'.join(parts)


def sql_seed(catalog, units, queries, summary):
    unit_rows = [(sql_id(u['id']), u['name']) for u in units]
    goods_rows = [(sql_id(c['id']), c['code'], c['name'], sql_id(c['unit_id']),
                   sql_id(c['source_material_id']), c['source_name'], c['method']) for c in catalog]
    query_rows = [(sql_id(q['id']), q['query'], q['status'], sql_id(q['expected_material_id']),
                   q['source_material_id'], q['group_id'], q['label_origin'],
                   q['negative_from_model'], q['negative_to_model']) for q in queries]
    header = f"""-- SYNTHETIC THESIS DATA. No historical invoice or source catalog rows are updated.
-- Run in the same test database as the Engine source ({summary['source_id']}).
-- Set the APPLICATION CompanyID below, exactly as used by the UI/gRPC.
-- Create that test company in the application first. Its MaterialGoods table must be empty.
-- Do not execute against the original company or describe this dataset as unmodified real data.
SET NOCOUNT ON;
SET XACT_ABORT ON;
DECLARE @TargetCompanyIdApplication uniqueidentifier = NULL; -- <<< FILL THIS ONE VALUE
DECLARE @RunId varchar(32) = '{summary['run_id']}';
IF @TargetCompanyIdApplication IS NULL
    THROW 51000, 'Set @TargetCompanyIdApplication to the new test company application UUID.', 1;
IF @TargetCompanyIdApplication IN ('{summary['source_company_id']}', '00000000-0000-0000-0000-000000000000')
    THROW 51000, 'Use a different nonempty TEST company; the source company is blocked.', 1;
DECLARE @s char(36) = CONVERT(char(36), @TargetCompanyIdApplication);
DECLARE @TargetCompanyId uniqueidentifier = CONVERT(uniqueidentifier,
    SUBSTRING(@s,7,2)+SUBSTRING(@s,5,2)+SUBSTRING(@s,3,2)+SUBSTRING(@s,1,2)+'-'
    +SUBSTRING(@s,12,2)+SUBSTRING(@s,10,2)+'-'+SUBSTRING(@s,17,2)+SUBSTRING(@s,15,2)+SUBSTRING(@s,19,18));
IF @TargetCompanyId = '{sql_id(summary['source_company_id'])}'
    THROW 51000, 'Source company is blocked.', 1;

DROP TABLE IF EXISTS #Queries;
DROP TABLE IF EXISTS #Goods;
DROP TABLE IF EXISTS #Units;
CREATE TABLE #Units (ID uniqueidentifier NOT NULL PRIMARY KEY, Name nvarchar(50) NOT NULL);
CREATE TABLE #Goods (ID uniqueidentifier NOT NULL PRIMARY KEY, Code nvarchar(50) NOT NULL,
    Name nvarchar(512) NOT NULL, UnitID uniqueidentifier NULL, SourceID uniqueidentifier NOT NULL,
    SourceName nvarchar(512) NOT NULL, Method varchar(40) NOT NULL);
CREATE TABLE #Queries (ID uniqueidentifier NOT NULL PRIMARY KEY, QueryText nvarchar(512) NOT NULL,
    ExpectedStatus varchar(6) NOT NULL, ExpectedID uniqueidentifier NULL,
    SourceMaterialApplicationID char(36) NOT NULL, GroupID char(36) NOT NULL,
    LabelOrigin varchar(80) NOT NULL, OldModel nvarchar(40) NULL, NewModel nvarchar(40) NULL);
"""
    if summary.get('source_database'):
        header = ("IF DB_NAME() <> " + literal(summary['source_database'])
                  + " THROW 51000, 'Run this script in the documented test source database.', 1;\n") + header
    body = insert_values('#Units', ['ID', 'Name'], unit_rows)
    body += insert_values('#Goods', ['ID', 'Code', 'Name', 'UnitID', 'SourceID', 'SourceName', 'Method'], goods_rows)
    body += insert_values('#Queries', ['ID', 'QueryText', 'ExpectedStatus', 'ExpectedID', 'SourceMaterialApplicationID', 'GroupID', 'LabelOrigin', 'OldModel', 'NewModel'], query_rows)
    footer = f"""
BEGIN TRY
BEGIN TRANSACTION;
IF SCHEMA_ID(N'thesis_benchmark') IS NULL EXEC(N'CREATE SCHEMA thesis_benchmark');
IF OBJECT_ID(N'thesis_benchmark.MatchingDataset', N'U') IS NULL
    CREATE TABLE thesis_benchmark.MatchingDataset (
        RunID varchar(32) NOT NULL PRIMARY KEY, CompanyID uniqueidentifier NOT NULL,
        CompanyApplicationID uniqueidentifier NOT NULL, IsSynthetic bit NOT NULL,
        CreatedAtUtc datetime2 NOT NULL, CatalogCount int NOT NULL, QueryCount int NOT NULL);
IF OBJECT_ID(N'thesis_benchmark.MatchingQuery', N'U') IS NULL
    CREATE TABLE thesis_benchmark.MatchingQuery (
        RunID varchar(32) NOT NULL, ID uniqueidentifier NOT NULL, CompanyID uniqueidentifier NOT NULL,
        QueryText nvarchar(512) NOT NULL, ExpectedStatus varchar(6) NOT NULL,
        ExpectedMaterialGoodsID uniqueidentifier NULL, SourceMaterialApplicationID char(36) NOT NULL,
        GroupID char(36) NOT NULL, LabelOrigin varchar(80) NOT NULL,
        OldModel nvarchar(40) NULL, NewModel nvarchar(40) NULL, IsSynthetic bit NOT NULL,
        CONSTRAINT PK_ThesisMatchingQuery PRIMARY KEY (RunID, ID),
        CONSTRAINT CK_ThesisMatchingQueryLabel CHECK (
            (ExpectedStatus='SELECT' AND ExpectedMaterialGoodsID IS NOT NULL) OR
            (ExpectedStatus='NONE' AND ExpectedMaterialGoodsID IS NULL)));
IF OBJECT_ID(N'thesis_benchmark.CatalogProvenance', N'U') IS NULL
    CREATE TABLE thesis_benchmark.CatalogProvenance (
        RunID varchar(32) NOT NULL, MaterialGoodsID uniqueidentifier NOT NULL,
        SourceMaterialGoodsID uniqueidentifier NOT NULL, OriginalName nvarchar(512) NOT NULL,
        TransformMethod varchar(40) NOT NULL, IsSynthetic bit NOT NULL,
        CONSTRAINT PK_ThesisCatalogProvenance PRIMARY KEY(RunID, MaterialGoodsID));
IF EXISTS (SELECT 1 FROM thesis_benchmark.MatchingDataset WHERE RunID=@RunId)
BEGIN
    IF NOT EXISTS (SELECT 1 FROM thesis_benchmark.MatchingDataset WHERE RunID=@RunId AND CompanyID=@TargetCompanyId)
        THROW 51000, 'This seed has already been used in a different company. Generate a new seed.', 1;
    IF (SELECT COUNT(*) FROM dbo.MaterialGoods WHERE CompanyID=@TargetCompanyId) <> {len(catalog)}
        OR EXISTS (SELECT 1 FROM #Goods g LEFT JOIN dbo.MaterialGoods m ON m.ID=g.ID
                   WHERE m.ID IS NULL OR m.CompanyID<>@TargetCompanyId OR m.MaterialGoodsName<>g.Name OR m.MaterialGoodsCode<>g.Code OR m.IsActive<>1)
        OR (SELECT COUNT(*) FROM thesis_benchmark.MatchingQuery WHERE RunID=@RunId) <> {len(queries)}
        OR EXISTS (SELECT 1 FROM #Queries q LEFT JOIN thesis_benchmark.MatchingQuery x ON x.RunID=@RunId AND x.ID=q.ID
                   WHERE x.ID IS NULL OR x.QueryText COLLATE Latin1_General_100_BIN2<>q.QueryText COLLATE Latin1_General_100_BIN2
                     OR x.ExpectedStatus<>q.ExpectedStatus OR x.CompanyID<>@TargetCompanyId
                     OR ISNULL(CONVERT(char(36),x.ExpectedMaterialGoodsID),'')<>ISNULL(CONVERT(char(36),q.ExpectedID),''))
        THROW 51000, 'Previously seeded catalog/query count or contents changed. Do not silently reuse.', 1;
    COMMIT;
    SELECT 'ALREADY_INSERTED_UNCHANGED' AS Status, @RunId AS RunID;
    RETURN;
END;
IF EXISTS (SELECT 1 FROM dbo.MaterialGoods WHERE CompanyID=@TargetCompanyId)
    THROW 51000, 'The test company already has goods. Use an empty company; no source data is removed.', 1;
IF EXISTS (SELECT 1 FROM dbo.MaterialGoods m JOIN #Goods g ON g.ID=m.ID)
    THROW 51000, 'Synthetic material ID collision. Generate a different seed.', 1;
IF EXISTS (SELECT 1 FROM dbo.Unit u JOIN #Units n ON u.ID=n.ID WHERE u.CompanyID<>@TargetCompanyId OR u.CompanyID IS NULL)
    THROW 51000, 'Synthetic unit ID collision. Generate a different seed.', 1;

-- Reuse a test-company unit with the same name; never reference another company's units.
UPDATE g SET UnitID=existing.ID
FROM #Goods g JOIN #Units seedUnit ON seedUnit.ID=g.UnitID
CROSS APPLY (SELECT TOP(1) u.ID FROM dbo.Unit u
             WHERE u.CompanyID=@TargetCompanyId AND u.UnitName=seedUnit.Name ORDER BY u.ID) existing;
INSERT INTO dbo.Unit (ID, CompanyID, UnitName, IsActive)
SELECT u.ID, @TargetCompanyId, u.Name, 1 FROM #Units u
WHERE NOT EXISTS (SELECT 1 FROM dbo.Unit e WHERE e.CompanyID=@TargetCompanyId AND e.UnitName=u.Name);
INSERT INTO dbo.MaterialGoods
    (ID, CompanyID, MaterialGoodsCode, MaterialGoodsName, MaterialGoodsType, UnitID, IsActive, IsSecurity)
SELECT ID, @TargetCompanyId, Code, Name, 0, UnitID, 1, 0 FROM #Goods;
INSERT INTO thesis_benchmark.CatalogProvenance
    (RunID, MaterialGoodsID, SourceMaterialGoodsID, OriginalName, TransformMethod, IsSynthetic)
SELECT @RunId, ID, SourceID, SourceName, Method, 1 FROM #Goods;
INSERT INTO thesis_benchmark.MatchingQuery
    (RunID, ID, CompanyID, QueryText, ExpectedStatus, ExpectedMaterialGoodsID,
     SourceMaterialApplicationID, GroupID, LabelOrigin, OldModel, NewModel, IsSynthetic)
SELECT @RunId, ID, @TargetCompanyId, QueryText, ExpectedStatus, ExpectedID,
    SourceMaterialApplicationID, GroupID, LabelOrigin, OldModel, NewModel, 1 FROM #Queries;
INSERT INTO thesis_benchmark.MatchingDataset
    (RunID, CompanyID, CompanyApplicationID, IsSynthetic, CreatedAtUtc, CatalogCount, QueryCount)
VALUES (@RunId, @TargetCompanyId, @TargetCompanyIdApplication, 1, SYSUTCDATETIME(), {len(catalog)}, {len(queries)});
IF EXISTS (SELECT 1 FROM #Queries q LEFT JOIN #Goods g ON q.ExpectedID=g.ID
           WHERE q.ExpectedStatus='SELECT' AND g.ID IS NULL)
    THROW 51000, 'A SELECT target is missing from this catalog.', 1;
COMMIT;
SELECT @RunId AS RunID, @TargetCompanyIdApplication AS CompanyApplicationID,
    @TargetCompanyId AS CompanyDatabaseID, {len(catalog)} AS CatalogCount,
    {summary['catalog_names_modified']} AS ModifiedNames,
    {summary['positive_queries']} AS SelectQueries, {summary['negative_queries']} AS NoneQueries;
END TRY
BEGIN CATCH
    IF @@TRANCOUNT > 0 ROLLBACK;
    THROW;
END CATCH;
"""
    return header + body + footer


def write_csv(path, rows):
    with path.open('w', encoding='utf-8-sig', newline='') as stream:
        writer = csv.DictWriter(stream, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


def save(dataset, output, seed, ratio):
    catalog, units, queries, summary = make_seed(dataset, seed, ratio)
    output.mkdir(parents=True, exist_ok=False)
    for name, value in [('catalog', catalog), ('units', units), ('queries', queries), ('summary', summary)]:
        (output / (name + '.json')).write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding='utf-8')
    write_csv(output / 'catalog-preview.csv', catalog)
    write_csv(output / 'queries-preview.csv', queries)
    write_csv(output / 'no-match-review.csv', [q for q in queries if q['status'] == 'NONE'])
    (output / 'insert-test-company.sql').write_text(sql_seed(catalog, units, queries, summary), encoding='utf-8-sig')
    (output / 'README.md').write_text(
        '# Bộ thử mô phỏng cho công ty riêng\n\n'
        f"Catalog: {len(catalog)} VTHH; đổi tên và mã quản lý {summary['catalog_names_modified']} mục "
        f"({summary['catalog_modification_rate']:.2%}). SELECT: {summary['positive_queries']}; NONE: {summary['negative_queries']}.\n\n"
        'Mở `insert-test-company.sql`, điền `@TargetCompanyIdApplication` bằng UUID dùng trên ứng dụng/gRPC, '
        'rồi chạy trong database test của source. Script tự chuyển sang thứ tự UUID của SQL Server. '
        'Công ty phải chưa có VTHH; script không xóa hoặc cập nhật catalog gốc. '
        'Toàn bộ INSERT nằm trong transaction. Không chạy phần VALUES rời với phần kiểm tra.\n\n'
        'SQL nạp catalog vào bảng `dbo.MaterialGoods`, đơn vị vào `dbo.Unit`; query và nhãn nằm riêng trong '
        '`thesis_benchmark.MatchingQuery`. Không tạo hóa đơn hay chứng từ kế toán giả trong bảng nghiệp vụ. '
        'Các VTHH phục vụ truy hồi, có MaterialGoodsType=0 và không sao chép cấu hình tài khoản/kho kế toán.\n\n'
        'Tên SELECT giữ nguyên từ các cặp hóa đơn trùng tên nguồn. Catalog dùng biến thể viết tắt, bỏ dấu '
        'hoặc đảo mô tả; mọi token chứa số được giữ nguyên để bảo toàn model, hàm lượng, kích cỡ và quy cách. '
        f"{summary['historical_nonidentical_queries_excluded']} query lịch sử khác tên chưa được thẩm định "
        'không được dùng để tạo nhãn SELECT. '
        f"Loại thêm {summary['ambiguous_exact_name_queries_excluded']} query có nhiều ID cùng tên sau chuẩn hóa "
        'dấu/khoảng trắng/ký tự phân cách để tránh gán một đáp án duy nhất cho trường hợp trùng sản phẩm.\n\n'
        'NONE được dựng bằng cách đổi một chữ số trong model ở tên sản phẩm; model mới không xuất hiện trong '
        'catalog test. Mã quản lý nội bộ không được dùng làm căn cứ tạo NONE. Đây là sản phẩm giả định, '
        'không phải bằng chứng rằng hóa đơn thực tế không có mã phù hợp. Xem `no-match-review.csv` trước khi chấm. '
        'Các model là nhãn định danh được giả định trong bộ mô phỏng; cần duyệt cả các tên viết thiếu model/alias '
        'nếu muốn dùng như nhãn chuẩn về ngữ nghĩa.\n\n'
        f"NONE được tạo từ {summary['negative_parent_products']} sản phẩm gốc; tối đa "
        f"{summary['negative_max_per_parent']} biến thể/sản phẩm. Khi chia dev/test, giữ cùng `group_id` "
        'và các tên tương đương/cùng họ model trong một tập. '
        'Không gọi đây là dữ liệu thật hoặc thay thế kết quả đo trên dữ liệu thật; chưa chạy mô hình hay sinh số đo.\n\n'
        'Sau INSERT, reindex riêng công ty test bằng script hiện có. Đổi CompanyId trong lệnh reindex sang '
        'công ty test; không dùng ID công ty nguồn. Tạo queries dùng cho harness bằng:\n\n'
        '```powershell\npython scripts/build_synthetic_company_seed.py materialize --dataset <thu-muc-bo-nay> '
        '--company-id <APPLICATION-UUID> --output <tep-queries-moi.json>\n```\n', encoding='utf-8')
    files = {p.name: sha(p) for p in sorted(output.iterdir()) if p.is_file()}
    (output / 'manifest.json').write_text(json.dumps({'builder_sha256': sha(Path(__file__)), 'files': files}, indent=2), encoding='utf-8')
    print(json.dumps({'output': str(output), **summary}, ensure_ascii=False))


def materialize(dataset, company_id, output, id_map=None):
    company_id = str(uuid.UUID(company_id))
    manifest = json.loads((dataset / 'manifest.json').read_text(encoding='utf-8'))
    for name, checksum in manifest['files'].items():
        if sha(dataset / name) != checksum:
            # Users intentionally edit the one CompanyID placeholder in SQL; data files remain frozen.
            if name not in {'insert-test-company.sql', 'update-test-company.sql', 'rollback-test-company.sql'}:
                raise ValueError('Synthetic dataset checksum mismatch: ' + name)
    summary = json.loads((dataset / 'summary.json').read_text(encoding='utf-8'))
    explicit_source_update = (summary.get('sql_mode') == 'update_existing'
                              and summary.get('source_company_update_explicit') is True
                              and summary.get('target_company_id') == company_id)
    if (company_id == str(uuid.UUID(int=0))
            or (company_id == summary['source_company_id'] and not explicit_source_update)):
        raise ValueError('Use a separate nonempty test company')
    if summary.get('target_company_id') and summary['target_company_id'] != company_id:
        raise ValueError('Company differs from the explicitly pinned update target')
    if output.exists():
        raise FileExistsError(output)
    queries = json.loads((dataset / 'queries.json').read_text(encoding='utf-8'))
    mapping = None
    if summary.get('sql_mode') == 'update_existing':
        if id_map is None:
            raise ValueError('UPDATE mode requires --id-map from the executed SQL; seed IDs may differ from existing IDs')
        catalog = json.loads((dataset / 'catalog.json').read_text(encoding='utf-8'))
        mapping = {}
        with id_map.open(encoding='utf-8-sig', newline='') as stream:
            for row in csv.DictReader(stream):
                if (row['run_id'].strip() != summary['update_run_id']
                        or str(uuid.UUID(row['company_id_application'].strip())) != company_id):
                    raise ValueError('ID-map belongs to another update run or company')
                seed = sql_id(row['seed_material_id_db'].strip())
                target = sql_id(row['target_material_id_db'].strip())
                if seed in mapping or target in mapping.values():
                    raise ValueError('Duplicate seed or existing material ID in ID-map')
                mapping[seed] = target
        if mapping.keys() != {c['id'] for c in catalog}:
            raise ValueError('Incomplete or unexpected catalog ID-map')
    elif id_map is not None:
        raise ValueError('--id-map is only used with an UPDATE dataset')
    result = [{'queryId': q['id'], 'rawDescription': q['query'], 'sourceId': summary['source_id'],
               'companyId': company_id, 'expectedStatus': q['status'],
               'expectedMaterialGoodsIds': ([mapping[q['expected_material_id']] if mapping is not None else q['expected_material_id']]
                                            if q['expected_material_id'] else []),
               'datasetRunId': summary.get('update_run_id', summary['run_id']),
               'groupId': q['group_id'], 'synthetic': True} for q in queries]
    with output.open('x', encoding='utf-8') as stream:
        json.dump(result, stream, ensure_ascii=False, indent=2)
    print(json.dumps({'output': str(output), 'queries': len(result), 'company_id': company_id}))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    builder = commands.add_parser('build')
    builder.add_argument('--historical-dataset', type=Path, required=True)
    builder.add_argument('--output', type=Path, required=True)
    builder.add_argument('--seed', type=int, default=20261217)
    builder.add_argument('--modify-ratio', type=float, default=.7)
    render = commands.add_parser('materialize')
    render.add_argument('--dataset', type=Path, required=True)
    render.add_argument('--company-id', required=True)
    render.add_argument('--id-map', type=Path, help='Required after UPDATE: CSV result exported by the SQL script')
    render.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if args.command == 'build':
        save(args.historical_dataset, args.output, args.seed, args.modify_ratio)
    else:
        materialize(args.dataset, args.company_id, args.output, args.id_map)


if __name__ == '__main__':
    main()

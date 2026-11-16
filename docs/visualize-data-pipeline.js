"use strict";

const PipelineAtlas = (() => {
  const context = {
    companyId: "10000000-0000-4000-8000-000000000001",
    userId: "demo-user",
    invoiceId: "30000000-0000-4000-8000-000000000001",
    sourceId: "eb99-gr1",
    database: "EB99_GR1",
    routingKey: "133_1",
    modelId: "intfloat/multilingual-e5-small@919cfbe11fbf4f1b9bb321007c46c14feaf84227",
    timestamp: Date.UTC(2026, 9, 14, 3, 0, 0)
  };
  const caseInfo = [
    { title: "Bút chì 2B CC30", note: "Exact → 1.0, nhưng vẫn SUGGESTED", expected: 0, unit: "Cây", pack: "Hộp", rate: 12 },
    { title: "Bút gel 0.5mm xanh TL-027", note: "Lexical chọn nhầm màu → xem HYBRID", expected: 2, unit: "Cây", pack: "Hộp", rate: 12 },
    { title: "Dầu bôi trơn 0.5L", note: "0.5L → 500ml; khác với đơn vị bán", expected: 4, unit: "Chai", pack: "Thùng", rate: 24 }
  ];
  const state = { example: 0, tab: "query", mode: "legacy", step: 0 };
  let codeBlocks = [];
  const escapeHtml = value => String(value).replace(/[&<>"']/g, character => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[character]));
  const json = value => JSON.stringify(value, null, 2);
  const badge = (text, tone = "") => `<span class="tag ${tone}">${escapeHtml(text)}</span>`;
  const callout = (text, warning = false) => `<div class="callout${warning ? " warn" : ""}">${text}</div>`;
  const feature = (label, value) => `<div class="feature"><span class="feature-label">${escapeHtml(label)}</span><div class="feature-value">${escapeHtml(value)}</div></div>`;
  const fields = rows => `<dl class="field-list">${rows.map(([name, type, explanation]) => `<div><dt><code>${escapeHtml(name)}</code><span class="type">${escapeHtml(type)}</span></dt><dd>${escapeHtml(explanation)}</dd></div>`).join("")}</dl>`;
  const table = (headers, rows) => `<div class="table-wrap"><table><thead><tr>${headers.map(header => `<th>${escapeHtml(header)}</th>`).join("")}</tr></thead><tbody>${rows.map(row => `<tr>${row.map(value => `<td>${value}</td>`).join("")}</tr>`).join("")}</tbody></table></div>`;
  const score = value => `<span class="score"><span class="score-track"><span class="score-fill" style="width:${Math.max(0, Math.min(1, value)) * 100}%"></span></span>${value.toFixed(4)}</span>`;

  function code(label, value) {
    const text = typeof value === "string" ? value : json(value);
    const blockIndex = codeBlocks.push(text) - 1;
    const highlighted = escapeHtml(text).replace(/(&quot;(?:[^&]|&(?!quot;)|&quot;(?!\s*[:,}\]]))*?&quot;\s*:|&quot;.*?&quot;|\btrue\b|\bfalse\b|\bnull\b|-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)/g, token => {
      const tone = token.startsWith("&quot;") ? (token.endsWith(":") ? "key" : "string") : /true|false|null/.test(token) ? "bool" : "number";
      return `<span class="json-${tone}">${token}</span>`;
    });
    return `<section class="code-card"><div class="code-label"><span>${escapeHtml(label)}</span><button type="button" data-copy="${blockIndex}" aria-label="Copy ${escapeHtml(label)}">Copy</button></div><pre><code>${highlighted}</code></pre></section>`;
  }

  function unitsFor(materialIndex) {
    const info = materialIndex < 4 ? caseInfo[0] : caseInfo[2];
    return [
      { unitId: `40000000-0000-4000-8000-${String(materialIndex * 2 + 1).padStart(12, "0")}`, unitName: info.unit, convertRate: 1, mainUnit: true, formula: "*", orderNumber: 0 },
      { unitId: `40000000-0000-4000-8000-${String(materialIndex * 2 + 2).padStart(12, "0")}`, unitName: info.pack, convertRate: info.rate, mainUnit: false, formula: "*", orderNumber: 1 }
    ];
  }

  function rowsFor(materialIndex) {
    const material = PIPELINE_EXAMPLES.catalog[materialIndex];
    return unitsFor(materialIndex).map(unit => ({
      material_goods_id: material.id,
      material_goods_code: material.materialGoodsCode,
      material_goods_name: material.materialGoodsName,
      repository_id: "50000000-0000-4000-8000-000000000001",
      reponsitory_account: "1561",
      revenue_account: "5111",
      expense_account: "632",
      unit_id: unit.unitId,
      unit_name: unit.unitName,
      convert_rate: unit.convertRate,
      formula: unit.formula,
      main_unit: unit.mainUnit,
      order_number: unit.orderNumber
    }));
  }

  function hybridFor(exampleIndex) {
    const desired = caseInfo[exampleIndex].expected;
    const opposite = desired + 1;
    const features = PIPELINE_EXAMPLES.examples[exampleIndex].query;
    const exact = exampleIndex !== 1;
    const ranks = exampleIndex === 1 ? [[opposite, 1, 2], [desired, 2, 1]] : [[desired, 1, 1], [opposite, 2, 2]];
    return ranks.map(([materialIndex, lexicalRank, semanticRank]) => {
      const rawRrf = 1 / (60 + lexicalRank) + 1 / (60 + semanticRank);
      const rrfScore = exact && materialIndex === desired ? 1 : Math.min(.999, rawRrf / (2 / 61));
      const document = documentFor(materialIndex);
      return {
        document,
        lexicalRank,
        semanticRank,
        score: rrfScore,
        exact: exact && materialIndex === desired,
        lexicalTieBreak: PIPELINE_EXAMPLES.examples[exampleIndex].candidates.find(candidate => candidate.materialGoodsId === document.materialGoodsId)?.score || 0,
        rrfScore,
        attributePenalty: 0,
        reranked: false,
        lexicalScore: lexicalRank === 1 ? 12.8 : 10.2,
        semanticScore: semanticRank === 1 ? .93 : .88,
        rerankerScore: null,
        hardConflicts: materialIndex === desired ? [] : exampleIndex === 1 ? ["color", "measurement_tip_mm"] : exampleIndex === 0 ? ["model_code"] : ["measurement_volume_ml"],
        queryLexicalKey: features.lexicalKey
      };
    });
  }

  function rankedFor(exampleIndex, mode) {
    if (mode === "legacy") {
      return PIPELINE_EXAMPLES.examples[exampleIndex].candidates.map(candidate => ({ ...candidate, materialIndex: PIPELINE_EXAMPLES.catalog.findIndex(material => material.id === candidate.materialGoodsId) }));
    }
    return hybridFor(exampleIndex).filter(candidate => candidate.hardConflicts.length === 0).map(candidate => ({
      materialGoodsId: candidate.document.materialGoodsId,
      materialGoodsCode: candidate.document.materialGoodsCode,
      materialGoodsName: candidate.document.materialGoodsName,
      materialIndex: caseInfo[exampleIndex].expected,
      score: candidate.score,
      source: candidate.exact ? "EXACT" : "RRF + ATTRIBUTES"
    }));
  }

  function responseFor(exampleIndex, mode) {
    const ranked = rankedFor(exampleIndex, mode);
    const grouped = ranked.map(candidate => ({ score: candidate.score, rows: rowsFor(candidate.materialIndex) }));
    return { results: { [PIPELINE_EXAMPLES.examples[exampleIndex].query.originalText]: {
      status: "SUGGESTED", confidence: ranked[0].score, matched: grouped[0], candidates: grouped.slice(1), evaluation_exposure_id: "", evaluation_required: false
    } } };
  }

  function queryStages(exampleIndex, mode) {
    const example = PIPELINE_EXAMPLES.examples[exampleIndex];
    const features = example.query;
    const info = caseInfo[exampleIndex];
    const ranked = rankedFor(exampleIndex, mode);
    const expected = PIPELINE_EXAMPLES.catalog[info.expected];
    const itemId = `60000000-0000-4000-8000-${String(exampleIndex + 1).padStart(12, "0")}`;
    const response = responseFor(exampleIndex, mode);
    const stages = [
      { name: "Input & context", subtitle: "Message ≠ metadata", shape: "MatchRequest", title: "01 · Tách nội dung khỏi context", summary: "FE / BE / dbtservice là caller context; contract được minh họa chính xác ở biên gRPC Material Matching Service.", body: () => `
        <div class="panel-grid"><div>${code("Dòng hóa đơn nguồn · projection minh họa", { id: itemId, saBillTaxID: context.invoiceId, description: features.originalText, unitName: info.unit })}${code("gRPC headers · ngoài protobuf message", { "routing-key": context.routingKey })}</div>
        <div>${code("MatchRequest · tên field theo .proto", { descriptions: [features.originalText], company_id: context.companyId, user_id: context.userId, source_system: "demo-invoice", experiment_key: context.invoiceId })}${fields([
          ["descriptions", "repeated string", "Input matching. Một RPC có thể nhận toàn bộ descriptions của một hóa đơn."],
          ["company_id", "string / UUID", "Scope công ty; cùng routing-key để truy cập đúng database và catalog."],
          ["routing-key", "gRPC ASCII metadata", "Interceptor đưa vào datasource context. Không nằm trong MatchRequest."],
          ["experiment_key", "string", "Khóa ổn định để chia nhóm online evaluation, không phải query text."]
        ])}</div></div>${callout("<code>unitName</code>, invoice ID và line ID ở nguồn <strong>không tự động đi vào MatchRequest</strong>. Trong ví dụ, invoice ID được caller chủ động dùng làm <code>experiment_key</code>. Số lượng, đơn giá, tiền thuế không có field trong contract matching.", true)}` },
      { name: "Query features", subtitle: "Nhiều biểu diễn của text", shape: "QueryFeatures", title: "02 · Một chuỗi → nhiều tín hiệu", summary: "Normalize → alias expand → unit normalize → tokenize; attributes được trích trực tiếp từ raw input.", body: () => `
        ${badge("Java hiện tại · đã chạy trên mock catalog")}
        <div class="panel-grid"><div>${feature("ORIGINAL · giữ để làm key response / feedback", features.originalText)}${feature("SEMANTIC · giữ dấu, giữ casing, thay dấu gạch nối bằng khoảng trắng", features.semanticText)}${feature("RETRIEVAL · bỏ dấu + alias + chuẩn hóa đơn vị", features.retrievalText)}${feature("LEXICAL KEY · UPPERCASE cho exact", features.lexicalKey)}${feature("TOKENS · dùng cho Jaccard", features.tokens.join("  /  "))}</div><div>${code("QueryFeatures · logical view, attributes gom theo MeasurementKind", features)}${fields([
          ["semanticText", "String", "Đầu vào embedding query. Không dùng retrievalText đã mất dấu để embed."],
          ["retrievalText", "String", "Đầu vào lexical search; alias rỗng trong cả ba ví dụ này."],
          ["attributes", "MaterialAttributes", "Tập modelCodes, colors, measurements, families… Không phải mọi field đều scalar."],
          ["measurements", "Enum → Set<BigDecimal>", "View trực quan của các getter getMeasurements(kind), không khẳng định shape Jackson mặc định."]
        ])}</div></div>${callout(exampleIndex === 1 ? "<code>TL-027</code> bị tách thành <code>TL 027</code> trong text chuẩn hóa, nhưng <code>attributes.modelCodes</code> vẫn là <code>TL-027</code> vì extractor đọc raw input." : exampleIndex === 2 ? "<code>0.5L → 500ml</code> là dung tích sản phẩm trong mô tả. <code>Chai / Thùng</code> là đơn vị bán trong catalog: hai khái niệm khác nhau." : "Thuộc tính <code>PENCIL</code>, model <code>CC30</code> và feature <code>2b</code> được giữ riêng. LEGACY chưa dùng chúng để loại candidate.")}` },
      { name: "Retrieval", subtitle: mode === "legacy" ? "Pool theo công ty" : "Lexical + vector branches", shape: mode === "legacy" ? "List<MaterialGoodsCandidateRow>" : "HybridSearchBranches", title: "03 · Tìm các vật tư có thể khớp", summary: mode === "legacy" ? "SQL lấy active catalog theo companyId; projection nhỏ, chưa fan-out đơn vị tính." : "Read alias READY + sourceId + companyId + isActive. BM25 và kNN trả các hit độc lập.", body: () => mode === "legacy" ? `
        ${code("Catalog mock · projection cho scoring, không phải full SQL entity", PIPELINE_EXAMPLES.catalog)}
        ${fields([["id", "UUID", "Định danh vật tư, một record mỗi vật tư."], ["materialGoodsCode / materialGoodsName", "String", "Exact so với code/name; TokenSet và Fuzzy cũng lấy max(code, name)."], ["units / accounts", "chưa có trong projection", "Chỉ resolve cho shortlist ở bước output, không nhân bản candidate theo đơn vị."]])}
        ${callout("<strong>3 retrievers:</strong> Exact = 1 khi key trùng; TokenSet = Jaccard(tokens); Fuzzy = 1 − LevenshteinDistance / maxLength. Mỗi retriever trả <code>Candidate</code> có source và score.")}` : `
        ${badge("Rank / BM25 / kNN bên dưới: giả lập", "orange")}
        ${code("MaterialSearchQuery · embedding null nghĩa là chỉ lexical", { lexicalKey: features.lexicalKey, text: features.retrievalText, embedding: null })}
        ${code("TEI /embed · request mẫu nếu embedding được bật", { inputs: [`query: ${features.semanticText}`], truncate: true, normalize: true })}
        ${table(["Hit document", "Lexical rank", "BM25 score (mock)", "Vector rank", "kNN score (mock)"], hybridFor(exampleIndex).map(candidate => [escapeHtml(candidate.document.materialGoodsCode), candidate.lexicalRank, candidate.lexicalScore, candidate.semanticRank, candidate.semanticScore]))}
        ${fields([["document", "MaterialSearchDocument", "Hit mang full document và units[] từ index, không chỉ id/name/code."], ["rank", "int / 1-based", "RRF dùng thứ hạng, không cộng trực tiếp BM25 score với cosine/kNN score."], ["embedding", "float[] / nullable", "Nếu vector query có mặt thì kNN chạy. TEI/local ONNX là provider tùy cấu hình."]])}
        ${callout("JSON MaterialSearchQuery phía trên cố ý cho thấy nhánh <code>embedding: null</code>; bảng hai nhánh minh họa riêng tình huống embedding đã bật và trả vector. Không có model nào được gọi từ trang này.", true)}` },
      { name: "Ranking", subtitle: mode === "legacy" ? "Union → Top-5" : "RRF → attributes → rerank?", shape: mode === "legacy" ? "List<Candidate>" : "List<HybridMaterialCandidate>", title: "04 · Hợp nhất và xếp hạng", summary: mode === "legacy" ? "Merge theo materialGoodsId, giữ score cao nhất. Tie-break: code, rồi UUID. Mặc định Top-K = 5." : "RRF hợp nhất hit; exact ưu tiên. Attribute conflicts có thể loại candidate trước reranker tùy flag.", body: () => {
        if (mode === "legacy") {
          return `${badge("Điểm và thứ tự: Java hiện tại trên catalog mock")}${table(["Rank", "Vật tư", "Score", "Source"], ranked.map((candidate, index) => [index + 1, `<strong>${escapeHtml(candidate.materialGoodsCode)}</strong><br>${escapeHtml(candidate.materialGoodsName)}`, score(candidate.score), badge(candidate.source)]))}${code("Candidate · Top-1, source chỉ tồn tại nội bộ", example.candidates[0])}${callout(exampleIndex === 1 ? "<strong>Quan sát thực tế trên mock:</strong> Fuzzy xếp <code>GEL027D</code> (đỏ, 0.7mm) trên <code>GEL027X</code> (xanh, 0.5mm). Score string similarity không bảo đảm đúng thuộc tính. Chuyển HYBRID để xem kịch bản lọc metadata." : "Catalog không rỗng thì LEGACY vẫn trả Top-K, kể cả score thấp. Không có confidence threshold tự động biến kết quả yếu thành UNMATCHED.", true)}`;
        }
        const hybrid = hybridFor(exampleIndex);
        const accepted = hybrid.find(candidate => candidate.hardConflicts.length === 0);
        const { lexicalRank, semanticRank, hardConflicts, queryLexicalKey, ...internal } = accepted;
        return `${badge("Kịch bản rank/model giả lập · logic RRF theo code", "orange")}${feature("RRF · k = 60", "raw = Σ 1/(60 + rank); normalized = raw / (2/61); non-exact clamp ≤ 0.999; exact = 1")}${table(["Vật tư", "RRF / exact", "Attribute metadata", "Kết quả"], hybrid.map(candidate => [escapeHtml(candidate.document.materialGoodsCode), score(candidate.rrfScore), candidate.hardConflicts.length ? escapeHtml(candidate.hardConflicts.filter(conflict => !conflict.includes("is soft")).join(", ")) : "Không conflict", candidate.hardConflicts.length ? badge("Hard reject", "orange") : badge(candidate.exact ? "Exact bypass" : "Accepted")]))}
          ${code("HybridMaterialCandidate · Top-1, document đầy đủ trong object", internal)}
          ${callout("Reranker: <strong>skipped trong các ví dụ này</strong>. Chỉ còn một candidate sau lọc, hoặc Top-1 exact. Trong code còn có ambiguity margin, enabled flag và client readiness. Không bịa điểm reranker khi nó không chạy.")}
          <details><summary>Schema request reranker khi đủ điều kiện</summary>${code("TEI /rerank · mẫu schema, không thực thi cho ví dụ này", { query: features.semanticText, texts: [`${expected.materialGoodsName} | ${expected.materialGoodsCode} | ${info.unit} | ${info.pack}`, "Tên vật tư khác | CODE_KHAC | ĐVT"], raw_scores: false, return_text: false, truncate: true })}</details>
          ${callout("Nếu tất cả candidate bị attribute reject, code quay về base shortlist. Embedding lỗi → lexical-only; hybrid lỗi / không READY / query không có hit → legacy fallback. Đây là guardrail, không đảm bảo mọi gợi ý đều đúng.", true)}`;
      } },
      { name: "Output & units", subtitle: "Top-1 ≠ các đơn vị", shape: "MatchResponse", title: "05 · Gắn dữ liệu nghiệp vụ vào Top-K", summary: "LEGACY resolve SQL unit rows theo shortlist ID. HYBRID lấy units[] ngay trong document. Cùng flatten về MaterialGoodsRow.", body: () => `
        ${feature("RESULT KEY · nguyên văn đầu vào, không phải lexical key", features.originalText)}
        ${table(["Nhóm", "material_goods_code", "unit_name", "main_unit", "convert_rate"], rowsFor(ranked[0].materialIndex).map((row, index) => [index === 0 ? "matched.rows[0]" : "matched.rows[1]", escapeHtml(row.material_goods_code), escapeHtml(row.unit_name), String(row.main_unit), row.convert_rate]))}
        ${code("MatchResponse · projection theo tên field .proto; defaults hiển thị tường minh", response)}
        ${fields([["results", "map<string, InvoiceMatchingResult>", "Key là raw description. Hai item trùng mô tả có chung key; caller phải ghép lại invoice rows."], ["matched", "MatchedMaterialGoods", "Một vật tư Top-1; rows[] là tất cả đơn vị của chính vật tư này."], ["candidates", "repeated MatchedMaterialGoods", "Vật tư hạng 2..5; mỗi candidate có rows[] riêng."], ["confidence / score", "double", "Điểm ranking, không phải calibrated probability. Retrieval source, attributes và vector không có trong response proto."], ["evaluation_exposure_id / evaluation_required", "string / bool", "Ở ví dụ evaluation tắt nên rỗng / false. Chỉ có giá trị khi được assign và record exposure."]])}
        ${callout("<code>reponsitory_account</code> là tên field thực tế có lỗi chính tả, không tự sửa thành repository_account. <code>AUTO_MATCHED</code> tồn tại trong mô tả contract nhưng nhánh match hiện tại trả <code>SUGGESTED</code>, kể cả score = 1.", true)}` },
      { name: "Feedback", subtitle: "Lưu lựa chọn và lineage", shape: "MappingFeedbackRequest", title: "06 · Chốt lựa chọn, không chỉ lưu text", summary: "Mẫu dưới giả định user chọn đúng vật tư kỳ vọng và caller gửi đầy đủ danh sách candidate đã trình bày.", body: () => {
        const presented = ranked.map(candidate => candidate.materialGoodsId);
        const selectedIndex = presented.indexOf(expected.id);
        const feedback = { company_id: context.companyId, user_id: context.userId, invoice_id: context.invoiceId, external_item_id: itemId, raw_input: features.originalText, selected_material_goods_id: expected.id, presented_candidates: presented, evaluation_exposure_id: "", feedback_event_id: `${context.invoiceId}:${itemId}:save-v1`, top1_rating: ranked[0].materialGoodsId === expected.id ? "CORRECT" : "INCORRECT" };
        return `<div class="panel-grid"><div>${code("SubmitFeedback · RPC riêng sau lựa chọn", feedback)}</div><div>${code("MaterialGoodsMappingHistory · projection của record được lưu", { companyId: context.companyId, userId: context.userId, invoiceId: context.invoiceId, externalItemId: itemId, rawInput: features.originalText, materialGoodsId: expected.id, selectedRank: selectedIndex >= 0 ? selectedIndex + 1 : null, wasTop1: selectedIndex === 0, wasAutoMatched: false })}${fields([["presented_candidates", "repeated UUID string", "Cần đúng thứ tự thực sự hiển thị, gồm Top-1. Đây là dữ liệu caller phải gửi, không tự suy ra từ text."], ["selectedRank", "Integer / nullable", "indexOf(selected ID) + 1; null nếu chọn ngoài danh sách hoặc caller không gửi danh sách."], ["feedback_event_id", "stable string", "Khóa ổn định theo invoice / item / save version cho evaluation feedback."], ["evaluation_exposure_id", "string / optional", "Liên kết exposure nếu online evaluation bật. Không bắt buộc phải có cho history thông thường."]])}</div></div>${callout("Giữ Top-1 không đồng nghĩa auto-match: code history hiện đặt <code>wasAutoMatched=false</code>. Ghi feedback không đồng nghĩa model được train ngay; không có online-training step trong pipeline được minh họa.", true)}`;
      } }
    ];
    return stages;
  }

  function sourcePosition(materialIndex = 0) {
    return { changeLsn: "00000027:00000758:0003", commitLsn: "00000027:00000758:0005", transactionId: "demo-tx-42", sourceTimestampMs: context.timestamp, rawTopic: `cdc.${context.sourceId}.${context.database}.dbo.MaterialGoods`, rawPartition: 0, rawOffset: 1042 + materialIndex };
  }

  function documentFor(materialIndex, withVector = false) {
    const material = PIPELINE_EXAMPLES.catalog[materialIndex];
    const units = unitsFor(materialIndex);
    const normalizeKey = value => value.trim().replace(/[^\p{L}\p{N}.\s]/gu, " ").replace(/\s+/g, " ").normalize("NFD").replace(/[^\x00-\x7f]/g, "").toUpperCase().trim();
    const unitNames = units.map(unit => unit.unitName).join(" ");
    const document = {
      documentId: `${context.sourceId}|${context.companyId}|${material.id}`,
      sourceId: context.sourceId, database: context.database, companyId: context.companyId, materialGoodsId: material.id,
      isActive: true, tombstone: false,
      materialGoodsCode: material.materialGoodsCode, materialGoodsName: material.materialGoodsName, materialGoodsType: 0,
      normalizedCode: normalizeKey(material.materialGoodsCode), normalizedName: normalizeKey(material.materialGoodsName),
      searchText: `${material.materialGoodsCode} | ${material.materialGoodsName} | ${unitNames}`,
      semanticText: `${material.materialGoodsName} | ${material.materialGoodsCode} | ${unitNames}`,
      repositoryId: "50000000-0000-4000-8000-000000000001", reponsitoryAccount: "1561", revenueAccount: "5111", expenseAccount: "632",
      units,
      sourcePosition: sourcePosition(materialIndex), indexTopic: "material-goods-dirty-v1", indexPartition: 0, indexOffset: 82 + materialIndex, indexedAt: context.timestamp + 1500 + materialIndex * 100
    };
    if (withVector) {
      const values = Array.from({ length: 384 }, (_, index) => Math.sin((index + 1) * (materialIndex + 1) * .17));
      const norm = Math.sqrt(values.reduce((sum, value) => sum + value * value, 0));
      document.embeddingModelId = context.modelId;
      document.embedding = values.map(value => Number((value / norm).toFixed(7)));
    }
    return document;
  }

  function dirtyFor(exampleIndex) {
    const materialIndex = caseInfo[exampleIndex].expected;
    const material = PIPELINE_EXAMPLES.catalog[materialIndex];
    const position = sourcePosition(materialIndex);
    const key = `${context.sourceId}|${context.companyId}|${material.id}`;
    return {
      schemaVersion: 1,
      eventId: `${position.rawTopic}:${position.rawPartition}:${position.rawOffset}:${key}:MATERIAL_GOODS_CHANGED`,
      eventType: "MATERIAL_GOODS_DIRTY", sourceId: context.sourceId, database: context.database, sourceTable: "MaterialGoods",
      operation: "u", reason: "MATERIAL_GOODS_CHANGED", companyId: context.companyId, materialGoodsId: material.id,
      aliasId: null, aliasScope: null, alias: null, sourcePosition: position
    };
  }

  function swapUuidFields(value) {
    return value.split("-").map((part, index) => index < 3 ? part.match(/../g).reverse().join("") : part).join("-");
  }

  function databaseFor(materialIndex) {
    const document = documentFor(materialIndex);
    const units = document.units;
    return {
      MaterialGoods: [{
        ID: swapUuidFields(document.materialGoodsId), CompanyID: swapUuidFields(document.companyId),
        MaterialGoodsCode: document.materialGoodsCode, MaterialGoodsName: document.materialGoodsName,
        MaterialGoodsType: document.materialGoodsType, IsActive: document.isActive,
        UnitID: swapUuidFields(units[0].unitId), RepositoryID: swapUuidFields(document.repositoryId),
        ReponsitoryAccount: document.reponsitoryAccount, RevenueAccount: document.revenueAccount, ExpenseAccount: document.expenseAccount
      }],
      Unit: units.map(unit => ({ ID: swapUuidFields(unit.unitId), UnitName: unit.unitName })),
      MaterialGoodsConvertUnit: [{ MaterialGoodsID: swapUuidFields(document.materialGoodsId), UnitID: swapUuidFields(units[1].unitId), ConvertRate: units[1].convertRate, Formula: units[1].formula }]
    };
  }

  function rawKafkaFor(exampleIndex) {
    const materialIndex = caseInfo[exampleIndex].expected;
    const after = databaseFor(materialIndex).MaterialGoods[0];
    const position = sourcePosition(materialIndex);
    return {
      topic: position.rawTopic, partition: position.rawPartition, offset: position.rawOffset,
      key: { ID: after.ID },
      value: {
        before: { ...after, MaterialGoodsName: `${after.MaterialGoodsName} (tên cũ)` }, after,
        source: { db: context.database, schema: "dbo", table: "MaterialGoods", change_lsn: position.changeLsn, commit_lsn: position.commitLsn, ts_ms: position.sourceTimestampMs },
        op: "u", ts_ms: position.sourceTimestampMs + 200,
        transaction: { id: position.transactionId }
      }
    };
  }

  function dirtyKafkaFor(exampleIndex) {
    const document = documentFor(caseInfo[exampleIndex].expected);
    return { topic: document.indexTopic, partition: document.indexPartition, offset: document.indexOffset, key: document.documentId, value: dirtyFor(exampleIndex) };
  }

  function elasticsearchFor(exampleIndex) {
    const document = documentFor(caseInfo[exampleIndex].expected, true);
    return { _index: "material-goods-v1-000002", _id: document.documentId, _routing: `${context.sourceId}|${context.companyId}`, _version: document.indexOffset + 2, _source: document };
  }

  function indexMapping() {
    return { dynamic: "strict", properties: {
      materialGoodsId: { type: "keyword" }, companyId: { type: "keyword" }, sourceId: { type: "keyword" },
      materialGoodsName: { type: "text", analyzer: "material_text_analyzer", fields: { raw: { type: "keyword", normalizer: "material_keyword_normalizer" } } },
      searchText: { type: "text", analyzer: "material_text_analyzer" },
      semanticText: { type: "keyword", index: false, doc_values: false },
      units: { type: "object", enabled: false }, sourcePosition: { type: "object", enabled: false },
      embeddingModelId: { type: "keyword" },
      embedding: { type: "dense_vector", dims: 384, index: true, similarity: "cosine", index_options: { type: "hnsw", m: 16, ef_construction: 100 } },
      indexOffset: { type: "long" }, indexedAt: { type: "date", format: "epoch_millis" }
    } };
  }

  function indexComparison(exampleIndex) {
    const materialIndex = caseInfo[exampleIndex].expected;
    const database = databaseFor(materialIndex);
    const raw = rawKafkaFor(exampleIndex);
    const dirty = dirtyKafkaFor(exampleIndex);
    const stored = elasticsearchFor(exampleIndex);
    const document = stored._source;
    return `<div class="section-label"><h2>CÙNG MỘT VẬT TƯ · BA NƠI LƯU DỮ LIỆU</h2><span>Snapshot mock bám schema/code, không phải dump DB thật</span></div>
      <div class="data-hop-grid">
        <article class="data-hop">${badge("01 / SQL SERVER")}<h3>DB: nhiều bảng quan hệ</h3><p>1 MaterialGoods + 2 Unit + 1 ConvertUnit. Các ID bên dưới ở thứ tự UUID của SQL Server.</p>${code("dbo.MaterialGoods · projection", { ID: database.MaterialGoods[0].ID, CompanyID: database.MaterialGoods[0].CompanyID, MaterialGoodsCode: document.materialGoodsCode, MaterialGoodsName: document.materialGoodsName, UnitID: database.MaterialGoods[0].UnitID })}<button type="button" class="next-button" data-step="0">Xem cả 3 bảng →</button></article>
        <article class="data-hop">${badge("02 / KAFKA", "orange")}<h3>Kafka: raw rồi dirty</h3><p>Raw giữ before/after; normalizer phát dirty event chỉ rõ vật tư cần reload, không copy full row sang ES.</p>${code("Dirty ConsumerRecord · value đã decode JSON", { topic: dirty.topic, partition: dirty.partition, offset: dirty.offset, key: dirty.key, value: { eventType: dirty.value.eventType, materialGoodsId: dirty.value.materialGoodsId, sourcePosition: { rawTopic: raw.topic, rawPartition: raw.partition, rawOffset: raw.offset } } })}<button type="button" class="next-button" data-step="1">Raw Kafka →</button> <button type="button" class="next-button" data-step="2">Dirty Kafka →</button></article>
        <article class="data-hop">${badge("03 / ELASTICSEARCH")}<h3>ES: một document aggregate</h3><p>ID theo application UUID. units[] và metadata đi cùng document; embedding đủ 384 chiều ở phần chi tiết.</p>${code("Stored document · projection, không phải full _source", { _index: stored._index, _id: stored._id, _source: { materialGoodsName: document.materialGoodsName, units: document.units, embeddingModelId: document.embeddingModelId, indexOffset: document.indexOffset } })}<button type="button" class="next-button" data-step="5">Xem document + mapping →</button></article>
      </div>
      <details class="lineage-detail"><summary>Field lineage · DB → raw Kafka → dirty Kafka → Elasticsearch</summary>${table(["DB", "Kafka raw.value", "Kafka dirty.value", "ES _source", "Biến đổi"], [
        ["MaterialGoods.ID", "after.ID", "materialGoodsId", "materialGoodsId", "SqlServerUuidCodec đổi UUID byte-order"],
        ["MaterialGoods.CompanyID", "after.CompanyID", "companyId", "companyId", "Đổi UUID byte-order, giữ tenant scope"],
        ["MaterialGoodsCode / Name", "after.MaterialGoodsCode / Name", "Không mang theo", "materialGoodsCode / Name", "Indexer reload SQL, không lấy tên từ dirty"],
        ["MaterialGoods.UnitID → Unit.ID", "after.UnitID", "Chỉ parent material ID", "units[0] / mainUnit=true", "JOIN Unit; rate=1, formula='*' do query tạo"],
        ["ConvertUnit + Unit", "Topic riêng khi bảng đó đổi", "Parent material dirty", "units[1..N]", "Reload JOIN; rate/formula từ ConvertUnit"],
        ["Không có trong business row", "source.* + record topic/partition/offset", "sourcePosition", "sourcePosition", "Giữ provenance của raw event"],
        ["Không có", "Không có", "Dirty record topic/partition/offset", "indexTopic / indexPartition / indexOffset", "Metadata record indexer thực sự tiêu thụ"],
        ["Name + Code + Unit names", "Không có vector", "Không có vector", "semanticText → embedding[384]", "EmbeddingProvider tạo passage vector"],
        ["Không có", "Không có", "Record offset", "Bulk external version (ngoài _source)", "dirty offset + 2 cho CDC path"]
      ])}</details>${callout("<strong>Quan trọng:</strong> đường tới Elasticsearch có bước <code>indexer → SELECT lại DB</code>. Kafka dirty là tín hiệu invalidation, không phải bản sao đầy đủ của MaterialGoods.")}`;
  }

  function indexStages(exampleIndex) {
    const materialIndex = caseInfo[exampleIndex].expected;
    const database = databaseFor(materialIndex);
    const document = documentFor(materialIndex);
    const vectorDocument = documentFor(materialIndex, true);
    const rawRecord = rawKafkaFor(exampleIndex);
    const dirtyRecord = dirtyKafkaFor(exampleIndex);
    const stored = elasticsearchFor(exampleIndex);
    const sqlTypes = { ID: "uniqueidentifier / PK", CompanyID: "uniqueidentifier", MaterialGoodsCode: "text", MaterialGoodsName: "text", MaterialGoodsType: "integer", IsActive: "bit", UnitID: "uniqueidentifier / FK", RepositoryID: "uniqueidentifier", ReponsitoryAccount: "text", RevenueAccount: "text", ExpenseAccount: "text" };
    return [
      { name: "DB rows", subtitle: "MaterialGoods + Unit + ConvertUnit", shape: "3 SQL table projections", title: "01 · Dữ liệu gốc trong database", summary: "Snapshot mock sau UPDATE tên vật tư. Chỉ giữ các cột được pipeline sử dụng, không phải full schema của database.", body: () => `
        ${badge("DB rows giả lập · UUID theo thứ tự SQL Server", "orange")}
        ${feature("SOURCE DATABASE / ROUTING", `${context.database} / ${context.routingKey}`)}
        <h4>dbo.MaterialGoods · 1 row</h4>${table(["Column", "SQL type / role", "Value"], Object.entries(database.MaterialGoods[0]).map(([field, value]) => [`<code>${escapeHtml(field)}</code>`, escapeHtml(sqlTypes[field]), `<code>${escapeHtml(value)}</code>`]))}
        <div class="db-relation"><code>MaterialGoods.UnitID</code> → <code>Unit.ID</code><span>·</span><code>ConvertUnit.MaterialGoodsID</code> → <code>MaterialGoods.ID</code><span>·</span><code>ConvertUnit.UnitID</code> → <code>Unit.ID</code></div>
        <div class="panel-grid"><div>${code("dbo.Unit · 2 row projections", database.Unit)}</div><div>${code("dbo.MaterialGoodsConvertUnit · 1 row projection", database.MaterialGoodsConvertUnit)}</div></div>
        ${feature("UUID LINEAGE · cùng vật tư, hai cách biểu diễn", `${database.MaterialGoods[0].ID} (SQL/raw CDC) → ${document.materialGoodsId} (application/dirty/ES)`)}
        ${callout("<code>SqlServerUuidCodec</code> đảo byte trong ba field đầu của UUID. Vì vậy ID trong SQL/raw CDC không được copy nguyên văn thành <code>materialGoodsId</code> của dirty event. Các foreign key đều dùng cùng biểu diễn SQL để JOIN đúng.", true)}
        ${fields([["Main unit", "MaterialGoods.UnitID → Unit", "convertRate=1, mainUnit=true và formula='*' được SELECT tạo ra, không phải ba cột được đọc từ Unit."], ["Alternative units", "MaterialGoodsConvertUnit → Unit", "ConvertRate và Formula lấy từ bảng quy đổi. orderNumber do mapper gán theo rowNum."], ["3 bảng → 1 aggregate", "1 material + N units", "Không tạo một search document riêng cho mỗi đơn vị."]])}` },
      { name: "Kafka raw CDC", subtitle: "Topic / key / before / after", shape: "ConsumerRecord → RawCdcEvent", title: "02 · Bản ghi thay đổi được đưa lên Kafka", summary: "Mẫu UPDATE từ dbo.MaterialGoods. Topic/partition/offset thuộc Kafka record; before/after/source/transaction thuộc JSON value.", body: () => `
        ${badge("Raw record / key / offset: mock; shape bám connector và parser", "orange")}
        ${code("Raw ConsumerRecord · key/value đã decode JSON để dễ đọc", rawRecord)}
        ${callout("Connect cấu hình <code>key.converter.schemas.enable=false</code> và <code>value.converter.schemas.enable=false</code>: value bắt đầu trực tiếp bằng <code>before / after / source / op / transaction</code>, <strong>không có lớp payload bọc ngoài</strong>. Raw parser hiện yêu cầu <code>transaction.id</code>.", true)}
        ${fields([["key.ID", "UUID string theo SQL", "Ví dụ key dựa trên primary key. Normalizer dùng ID/CompanyID trong before/after để xác định aggregate, không dùng raw record key làm dirty key."], ["before / after", "row snapshots", "UPDATE có cả hai ảnh; after khớp snapshot MaterialGoods ở bước DB."], ["op", "c / u / d / r", "Create / update / delete / snapshot-read. Mẫu hiện tại là u."], ["source.* / transaction.id", "CDC provenance", "Database, table, change_lsn, commit_lsn, source ts_ms và transaction ID."], ["topic / partition / offset", "Kafka envelope", "Topic theo prefix.database.dbo.table; record position là nguồn của sourcePosition trong dirty event."]])}
        ${table(["Bảng được capture", "Raw topic theo cấu hình mẫu"], ["MaterialGoods", "MaterialGoodsConvertUnit", "Unit", "MaterialAlias"].map(name => [name, `<code>${escapeHtml(`cdc.${context.sourceId}.${context.database}.dbo.${name}`)}</code>`]))}
        ${callout("Thay đổi ở bảng Unit/ConvertUnit sẽ xuất hiện trên topic của chính bảng đó, rồi mapper tìm parent materials bị ảnh hưởng. Không giả định mọi SQL update đều nằm trên topic MaterialGoods.")}` },
      { name: "Kafka dirty event", subtitle: "Aggregate key + sourcePosition", shape: "ConsumerRecord<DirtyEventV1>", title: "03 · Normalizer phát message Kafka thứ hai", summary: "Raw topic được consume và chuyển thành material-goods-dirty-v1. Đây là tín hiệu reload theo aggregate, không phải full row nghiệp vụ.", body: () => `
        ${feature("DIRTY KEY = DOCUMENT ID", document.documentId)}
        ${code("Dirty ConsumerRecord · metadata record và JSON value tách rõ", dirtyRecord)}
        ${table(["Metadata", "Raw Kafka", "Dirty Kafka"], [["Topic", escapeHtml(rawRecord.topic), escapeHtml(dirtyRecord.topic)], ["Partition / offset", `${rawRecord.partition} / ${rawRecord.offset}`, `${dirtyRecord.partition} / ${dirtyRecord.offset}`], ["Key", escapeHtml(database.MaterialGoods[0].ID), escapeHtml(dirtyRecord.key)], ["Value chứa tên/đơn vị?", "after có cột của bảng vừa đổi", "Không; value chỉ mang ID / reason / lineage"]])}
        ${fields([["schemaVersion", "int = 1", "Version schema event, khác version model hoặc external version Elasticsearch."], ["eventId", "deterministic string", "rawTopic:partition:offset:key:reason theo mapper."], ["companyId / materialGoodsId", "application UUID string", "Đã qua SqlServerUuidCodec từ ID theo biểu diễn SQL."], ["sourcePosition", "SourcePositionV1", "Giữ nguyên raw record position + LSN + transaction; không thay rawOffset bằng dirty offset."]])}
        ${callout("Unit/ConvertUnit có thể fan-out nhiều parent materials. Alias có luồng <code>material-alias-dirty-v1</code> riêng. Indexer parse dirty key và kiểm tra khớp <code>sourceId|companyId|materialGoodsId</code> trước khi reload.")}` },
      { name: "Reload aggregate", subtitle: "Indexer SELECT lại DB", shape: "MaterialSearchDocument", title: "04 · Indexer quay lại DB để lấy dữ liệu đầy đủ", summary: "Dùng materialGoodsId trong dirty value để SELECT MaterialGoods và JOIN units. Không dựng document chỉ từ dirty message hoặc raw after.", body: () => `
        ${table(["Nguồn SQL", "Dữ liệu được đọc", "Field trong document"], [["MaterialGoods", "Code, Name, Type, Active, Repository, Accounts", "Các field nghiệp vụ + normalized/search/semantic text"], ["MaterialGoods.UnitID JOIN Unit", "Đơn vị chính", "units[0], rate=1, mainUnit=true"], ["MaterialGoodsConvertUnit JOIN Unit", "Đơn vị thay thế, ConvertRate, Formula", "units[1..N], mainUnit=false"]])}
        ${code("Aggregate trước embedding · null fields bỏ khỏi JSON", document)}
        ${fields([["documentId", "sourceId|companyId|materialGoodsId", "Một document cho đúng vật tư và tenant."], ["normalizedCode / normalizedName", "String", "Normalize code/name đơn thuần; không chạy alias/unit chain như query."], ["searchText", "String", "code | name | unitNames, phục vụ lexical."], ["semanticText", "String", "name | code | unitNames, dùng passage embedding."], ["sourcePosition / indexOffset", "raw lineage / dirty position", "sourcePosition lấy từ value; indexTopic/Partition/Offset lấy từ record indexer đang consume."]])}
        ${callout("Reload lấy trạng thái SQL tại thời điểm xử lý, nên có thể mới hơn raw after nếu DB đã có update tiếp theo. Nếu vật tư không còn, đổi scope hoặc inactive: document thành <code>isActive=false, tombstone=true</code>; active search sẽ không lấy nó.", true)}` },
      { name: "Passage embedding", subtitle: "Vector + model version", shape: "float[384]", title: "05 · Bổ sung vector trước khi ghi Elasticsearch", summary: "Embedding mã hóa semanticText; document vẫn giữ ID, tenant, units, accounts và source lineage.", body: () => `
        ${badge("Giá trị vector synthetic, không phải model output", "orange")}
        ${code("TEI /embed · request mẫu", { inputs: [`passage: ${document.semanticText}`], truncate: true, normalize: true })}
        <div class="panel-grid"><div>${feature("EMBEDDING SHAPE", "1 active document → float[384]")}${feature("MODEL ID · checkpoint pin theo cấu hình mẫu", context.modelId)}${feature("NORM · vector giả lập", Math.sqrt(vectorDocument.embedding.reduce((sum, value) => sum + value * value, 0)).toFixed(6))}</div><div>${code("Vector preview · 8 chiều đầu, không phải full embedding", { totalDimensions: 384, preview: vectorDocument.embedding.slice(0, 8), synthetic: true })}</div></div>
        ${fields([["query: / passage:", "E5 text prefix", "Query embedding và catalog passage embedding dùng prefix khác nhau."], ["embeddingModelId", "String", "Lưu model ID cùng document, không có sẵn trong DB/raw/dirty."], ["embedding", "float[]", "Indexer kiểm tra số chiều và đưa vector vào document trước bulk upsert."]])}
        ${callout("Trang chỉ tạo vector giả lập để thấy schema. Không dùng vector này đánh giá semantic similarity. Trong CDC indexer active document cần embed thành công mới tới bulk; không phải mọi document lỗi embedding đều vẫn được ghi không vector.", true)}` },
      { name: "Elasticsearch data", subtitle: "_source / mapping / routing", shape: "Bulk metadata + document", title: "06 · Dữ liệu lưu trong Elasticsearch", summary: "Ghi qua write alias. _id/routing/version ở bulk envelope; business data, units, vector và provenance ở document source.", body: () => `
        ${code("Bulk action · dòng 1 của mỗi NDJSON operation", { index: { _index: "material-goods-write-v1", _id: stored._id, routing: stored._routing, version: stored._version, version_type: "external_gte" } })}
        ${feature("PHYSICAL INDEX · giá trị mẫu theo dev profile, không phải xác nhận deployment", stored._index)}
        ${code("Document _source · metadata và nghiệp vụ, vector preview tách bên dưới", document)}
        <details><summary>Full stored document · logical view, đủ vector synthetic 384 chiều</summary>${code("Stored data · _id / _routing / _version ngoài _source", stored)}</details>
        <details><summary>Mapping thực tế · trích các field quan trọng</summary>${code("src/main/resources/search/material-goods-v1.json · mapping subset", indexMapping())}</details>
        ${table(["Field mapping", "Kiểu / index behavior", "Ý nghĩa"], [["ID / tenant", "keyword", "Exact/filter, không phân tích như text"], ["materialGoodsName / searchText", "text + analyzer", "Lexical search"], ["units / sourcePosition", "object, enabled=false", "Được giữ trong _source nhưng không parse/index subfields; không phải nested search"], ["semanticText", "keyword, index=false, doc_values=false", "Lưu input passage, không trực tiếp searchable"], ["embedding", "dense_vector, dims=384, cosine, HNSW", "Vector search"], ["indexedAt", "date, epoch_millis", "Thời điểm index metadata được tạo"]])}
        ${table(["Vị trí / version", "Giá trị mẫu", "Nguồn"], [["sourcePosition.rawOffset", rawRecord.offset, "Raw Kafka record"], ["indexOffset", dirtyRecord.offset, "Dirty Kafka record"], ["Bulk external version", `${dirtyRecord.offset} + 2 = ${stored._version}`, "CDC indexer path; không áp công thức này cho mọi reindex operation"]])}
        ${code("Search boundary · read alias + routing + tenant filters", { readAlias: "material-goods-read-v1", routing: stored._routing, filters: { sourceId: context.sourceId, companyId: context.companyId, isActive: true }, sourceExcludes: ["embedding"] })}
        ${callout("Search trả document từ read alias nhưng loại vector khỏi _source response để giảm payload. units[] vẫn đi tới bước matching để flatten thành MaterialGoodsRow. Read/write alias trỏ vào physical index; tên index mẫu ở đây không xác nhận alias đang trỏ đâu trên môi trường thật.")}` }
    ];
  }

  return { context, caseInfo, state, escapeHtml, json, badge, callout, feature, fields, table, code, unitsFor, rowsFor, hybridFor, rankedFor, responseFor, queryStages, documentFor, dirtyFor, swapUuidFields, databaseFor, rawKafkaFor, dirtyKafkaFor, elasticsearchFor, indexMapping, indexComparison, indexStages, getCodeBlocks: () => codeBlocks, resetCodeBlocks: () => { codeBlocks = []; } };
})();

function pipelineMetadataView() {
  const { context, state, caseInfo, fields, table, code, callout, escapeHtml } = PipelineAtlas;
  const features = PIPELINE_EXAMPLES.examples[state.example].query;
  const material = PIPELINE_EXAMPLES.catalog[caseInfo[state.example].expected];
  return `<div class="lineage-grid">
    <article class="lineage-card"><span class="tag">Business identity</span><h3>Đây là hàng hóa nào?</h3><p><code>materialGoodsId</code> + <code>companyId</code> + <code>sourceId</code> xác định đúng catalog. Name/code là nội dung nghiệp vụ, không thay thế UUID.</p></article>
    <article class="lineage-card"><span class="tag orange">Processing metadata</span><h3>Đã được xử lý thế nào?</h3><p>lexicalKey, tokens, attributes, source, rank và score dùng để retrieval/ranking. Phần lớn không được đưa vào MatchResponse.</p></article>
    <article class="lineage-card"><span class="tag gray">Provenance / evaluation</span><h3>Tới từ đâu, chọn ra sao?</h3><p>LSN / Kafka offset / model ID truy vết index. Invoice/item/exposure/event IDs nối kết feedback, không cùng vai trò với document ID.</p></article>
  </div>
  <div class="metadata-table">${table(["Field / nhóm", "Nguồn", "Đi qua đâu?", "Ra response?"], [
    ["raw description", "Invoice / caller", "descriptions → originalText → results map key → raw_input", "Có, key nguyên văn"],
    ["invoice/item ID", "Caller", "Không có trong MatchRequest; có trong SubmitFeedback. Invoice ID có thể dùng làm experiment_key", "Không, phải caller giữ"],
    ["routing-key", "gRPC header", "Interceptor → datasource context → sourceId lookup", "Không"],
    ["companyId", "Request / SQL / CDC", "SQL scope; document field; search filter / routing; feedback", "Không có trong MaterialGoodsRow"],
    ["materialGoodsId", "SQL catalog", "Candidate → document → MaterialGoodsRow → selected ID", "Có"],
    ["semanticText / lexicalKey / tokens", "QueryProcessor", "Embedding / lexical / TokenSet / Exact", "Không"],
    ["MaterialAttributes", "Raw input; candidate name + unit names", "Attribute validator khi được bật", "Không"],
    ["Candidate.source", "LEGACY retriever", "Union giữ candidate có max score", "Không"],
    ["BM25 / kNN score / RRF / penalty / rerankerScore", "HYBRID processing", "HybridMaterialCandidate; evaluation diagnostics nếu được ghi", "Chỉ final score / confidence"],
    ["unit_id / convert_rate / main_unit", "SQL unit aggregate", "units[] trong index → flatten thành rows[]", "Có"],
    ["embedding / embeddingModelId", "EmbeddingProvider", "Document → vector search; query vector tạm trong request", "Không"],
    ["sourcePosition / indexOffset / indexedAt", "CDC / indexer", "DirtyEvent → search document", "Không"],
    ["evaluation_exposure_id", "OnlineEvaluationService", "Response → caller → SubmitFeedback", "Có, khi evaluation eligible"],
    ["feedback_event_id / top1_rating", "Caller / user", "SubmitFeedback → online evaluation log; history lưu lựa chọn/rank", "Không thuộc MatchResponse"]
  ])}</div>
  <div class="panel-grid"><div>${code("Khóa không được nhầm lẫn · giá trị minh họa", { rawDescriptionKey: features.originalText, queryLexicalKey: features.lexicalKey, grpcRoutingKey: context.routingKey, elasticsearchRouting: `${context.sourceId}|${context.companyId}`, documentId: `${context.sourceId}|${context.companyId}|${material.id}`, materialGoodsId: material.id })}</div><div>${fields([
    ["1 source + 1 company", "N materials", "Multi-tenant isolation: không dùng mỗi materialGoodsId làm document key trên index chung."],
    ["1 material", "N unit rows", "Index: một object có units[]. Response: N flat rows lặp material ID."],
    ["N descriptions", "≤ N response map entries", "Trùng nguyên văn mô tả thì collapse key; không trả N item IDs."],
    ["1 query exposure", "0..N feedback events", "Caller giữ exposure ID và gửi event ID ổn định; không dùng raw text làm feedback identity."]
  ])}</div></div>${callout("<strong>Không phải mọi metadata đều đi tới FE:</strong> contract output chủ yếu giữ vật tư, đơn vị, score và evaluation fields. Muốn giải thích ranking cần xem internal/evaluation diagnostics, không tìm tokens/vector trong MaterialGoodsRow.")}`;
}

function pipelineSources() {
  const sources = [
    ["src/main/proto/material_matching.proto:20", "MatchRequest, MatchResponse, MaterialGoodsRow và SubmitFeedback; JSON trên trang dùng tên field .proto, không phải wire dump hay canonical ProtoJSON."],
    ["src/main/java/vn/softdreams/materialmatchingservice/grpc/GrpcRoutingInterceptor.java:24", "routing-key là gRPC metadata, gắn vào datasource context."],
    ["src/main/java/vn/softdreams/materialmatchingservice/query/QueryProcessor.java:28", "Normalize → alias → unit → tokens; attributes đọc raw input."],
    ["src/main/java/vn/softdreams/materialmatchingservice/retrieval/CandidateUnionService.java:39", "Merge max score, sort và Top-K. Features/scores trong pipeline-examples.js được lấy từ Java hiện tại trên mock catalog, alias identity."],
    ["src/main/java/vn/softdreams/materialmatchingservice/grpc/MaterialMatchingGrpcServiceImpl.java:204", "SUGGESTED, score, unit rows, candidates; fallback và map key raw description ở match()."],
    ["src/main/java/vn/softdreams/materialmatchingservice/search/HybridMaterialSearchService.java:93", "RRF normalized, exact ưu tiên, optional attribute filtering và optional reranker. Nhánh HYBRID trên trang là kịch bản giả lập."],
    ["src/main/java/vn/softdreams/materialmatchingservice/cdc/CdcChangeMapper.java:232", "Dirty key/eventId/reason và sourcePosition. Raw envelope chỉ là projection các field liên quan."],
    ["infra/kafka/connect/connect-distributed.properties:11", "Key/value JsonConverter đều schemas.enable=false: raw value không có lớp schema/payload bọc ngoài."],
    ["src/main/java/vn/softdreams/materialmatchingservice/cdc/RawCdcParser.java:20", "Parser đọc op/source/before/after/transaction từ root và yêu cầu transaction.id."],
    ["src/main/java/vn/softdreams/materialmatchingservice/util/SqlServerUuidCodec.java:1", "SQL Server UUID text order và application UUID order được chuyển đổi ở mapper/repository."],
    ["src/main/java/vn/softdreams/materialmatchingservice/search/MaterialSearchAggregateRepository.java:28", "Reload material + units, text representations, tombstone và index metadata."],
    ["src/main/java/vn/softdreams/materialmatchingservice/search/MaterialSearchIndexerService.java:1", "Passage embedding, dimension check, model ID và version offset + 2 của CDC path."],
    ["src/main/java/vn/softdreams/materialmatchingservice/search/ElasticsearchMaterialStore.java:1", "Bulk _id / routing / external_gte, read alias và tenant filters."],
    ["src/main/resources/search/material-goods-v1.json:15", "Mapping strict; units/sourcePosition object enabled=false, semanticText không index và vector dense_vector 384D."],
    ["src/main/java/vn/softdreams/materialmatchingservice/grpc/MaterialMatchingGrpcServiceImpl.java:318", "Feedback history: selectedRank, wasTop1, wasAutoMatched=false."],
    ["src/main/resources/config/application-dev.yml:114", "Dev profile và environment có thể override mode/flags. LEGACY/HYBRID trên trang là góc nhìn, không báo trạng thái deployment."]
  ];
  return `<ul>${sources.map(([path, explanation]) => `<li><code>${PipelineAtlas.escapeHtml(path)}</code><br>${PipelineAtlas.escapeHtml(explanation)}</li>`).join("")}</ul><p>Không đọc database thật, không gọi Kafka/Elasticsearch/TEI và không chứa credentials. Embedding 384 chiều là synthetic để minh họa schema. In/PDF chỉ xuất góc nhìn và bước hiện được chọn.</p>`;
}

function renderPipelineAtlas() {
  const { state, caseInfo, escapeHtml, resetCodeBlocks } = PipelineAtlas;
  resetCodeBlocks();
  const indexView = state.tab === "index";
  const metadataView = state.tab === "metadata";
  document.getElementById("examples").innerHTML = caseInfo.map((info, index) => `<button type="button" class="example" data-example="${index}" aria-pressed="${index === state.example}"><span class="case-id">RECORD 0${index + 1}</span><strong>${escapeHtml(info.title)}</strong><span class="case-note">${escapeHtml(info.note)}</span></button>`).join("");
  document.querySelectorAll("[data-tab]").forEach(button => button.setAttribute("aria-pressed", String(button.dataset.tab === state.tab)));
  document.querySelectorAll("[data-mode]").forEach(button => button.setAttribute("aria-pressed", String(button.dataset.mode === state.mode)));
  document.getElementById("mode-switch").hidden = indexView || metadataView;
  document.getElementById("lane-label").textContent = metadataView ? "IDENTITY / SHAPE / PROVENANCE" : indexView ? "OFFLINE / CATALOG MAINTENANCE" : "ONLINE / QUERY PROCESSING";
  document.getElementById("lane-title").textContent = metadataView ? "Metadata nào sống ở lớp nào?" : indexView ? "Data trong DB → Kafka → Elasticsearch" : "Từ raw description tới vật tư được chọn";
  document.getElementById("lane-note").textContent = metadataView ? "Payload là nội dung nghiệp vụ. Metadata cho biết scope, cách xử lý, nguồn gốc và khả năng nối kết dữ liệu." : indexView ? "Theo cùng một vật tư qua 3 bảng DB, raw/dirty Kafka records và ES document. Dữ liệu mock bám code; có bước indexer reload SQL. Đang theo vật tư kỳ vọng, không nhất thiết là Top-1 lexical." : state.mode === "legacy" ? "Nhánh SQL + lexical Java: features và điểm xếp hạng được chạy thực trên catalog giả lập 6 vật tư. Đây không phải kết quả trên database thật." : "Kịch bản HYBRID: giả định index READY, embedding và attribute validator đã bật. Rank / BM25 / kNN là mock; công thức và shape bám code. Không phản ánh deployment hiện tại.";
  const node = (title, caption, tone = "") => `<div class="flow-node ${tone}"><strong>${escapeHtml(title)}</strong><span>${escapeHtml(caption)}</span></div>`;
  const arrow = '<span class="flow-arrow" aria-hidden="true">→</span>';
  document.getElementById("overview").hidden = metadataView;
  document.getElementById("overview").innerHTML = indexView ? [node("SQL DB", "3 bảng quan hệ"), node("Kafka raw", "before / after"), node("Kafka dirty", "ID + sourcePosition"), node("SQL reload ↺", "material + units[]"), node("Embedding", "active doc · float[384]"), node("ES document", "_source / routing / version", "accent")].join(arrow) : [node("Raw input", "MatchRequest + headers"), node("QueryFeatures", "text / tokens / attributes"), `<div class="flow-branches">${state.mode === "legacy" ? node("Exact", "key == code / name") + node("TokenSet + Fuzzy", "string similarities") : node("Lexical", "BM25") + node("Vector", "kNN · optional", "optional")}</div>`, node(state.mode === "legacy" ? "Union Top-5" : "RRF + attributes", state.mode === "legacy" ? "max score / material ID" : "reranker nếu đủ điều kiện"), node("Output", "matched / candidates", "accent")].join(arrow);
  document.getElementById("index-comparison").hidden = !indexView;
  document.getElementById("index-comparison").innerHTML = indexView ? PipelineAtlas.indexComparison(state.example) : "";
  document.getElementById("explorer").hidden = metadataView;
  document.getElementById("metadata-view").hidden = !metadataView;
  if (metadataView) {
    document.getElementById("metadata-view").innerHTML = pipelineMetadataView();
    return;
  }
  const stages = indexView ? PipelineAtlas.indexStages(state.example) : PipelineAtlas.queryStages(state.example, state.mode);
  state.step = Math.min(state.step, stages.length - 1);
  document.getElementById("stages").innerHTML = stages.map((stage, index) => `<button type="button" class="stage-button" data-step="${index}" aria-current="${index === state.step ? "step" : "false"}"><span class="stage-index">0${index + 1}</span><span><strong>${escapeHtml(stage.name)}</strong><small>${escapeHtml(stage.subtitle)}</small></span></button>`).join("");
  const stage = stages[state.step];
  document.getElementById("inspector").innerHTML = `<header class="inspector-header"><div><h3>${escapeHtml(stage.title)}</h3><p>${escapeHtml(stage.summary)}</p></div><span class="shape">${escapeHtml(stage.shape)}</span></header>${stage.body()}<div class="inspector-footer"><span>Bước ${state.step + 1}/${stages.length} · Record 0${state.example + 1} · ${indexView ? "INDEXING" : state.mode.toUpperCase()}</span><button type="button" class="next-button" data-step="${(state.step + 1) % stages.length}">${state.step === stages.length - 1 ? "Quay về input ↺" : "Bước tiếp →"}</button></div>`;
}

if (typeof document !== "undefined") {
  document.getElementById("sources").innerHTML = pipelineSources();
  document.addEventListener("click", async event => {
    const button = event.target.closest("button");
    if (!button) { return; }
    const { state } = PipelineAtlas;
    if (button.hasAttribute("data-copy")) {
      const text = PipelineAtlas.getCodeBlocks()[Number(button.dataset.copy)];
      try {
        await navigator.clipboard.writeText(text);
        button.textContent = "Đã copy";
      } catch {
        const range = document.createRange();
        range.selectNodeContents(button.closest(".code-card").querySelector("pre"));
        const selection = window.getSelection();
        selection.removeAllRanges();
        selection.addRange(range);
        button.textContent = "Ctrl+C để copy";
      }
      return;
    }
    if (button.id === "print-button") { window.print(); return; }
    if (button.hasAttribute("data-example")) { state.example = Number(button.dataset.example); }
    else if (button.hasAttribute("data-tab")) { state.tab = button.dataset.tab; state.step = 0; }
    else if (button.hasAttribute("data-mode")) { state.mode = button.dataset.mode; }
    else if (button.hasAttribute("data-step")) { state.step = Number(button.dataset.step); }
    else { return; }
    renderPipelineAtlas();
    if (button.hasAttribute("data-step")) {
      const activeStep = document.querySelector('.stage-button[aria-current="step"]');
      activeStep.focus({ preventScroll: true });
    }
  });
  renderPipelineAtlas();
}

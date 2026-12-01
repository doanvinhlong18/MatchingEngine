# TEI embedding and reranker local

> Configuration checked on 2026-10-14. See [documentation status and evidence](../../docs/README.md).

The local stack serves embedding on `8093` and Phase 3 reranking on `8094`. It does not change Matching Engine HTTP `8084` or gRPC `9095`.

For the ADAPTIVE pipeline, run `scripts/start.ps1 -EmbeddingOnly` and verify with
`scripts/test-infrastructure.ps1 -EmbeddingOnly`. Python joint inference runs in the separate
`MaterialGoodsMatchingInference` project on `8095`; GTE is only needed for HYBRID/rollback.
See the [adaptive runbook](../../docs/adaptive-matching-runbook.md).

## Pinned runtime

- TEI CPU `1.9.3`, pinned to Linux AMD64 digest `sha256:c26a226262ad4ff3330fb30b76653c1bb65da2fcf413b92284545a010e0a8a48`.
- Model revision `919cfbe11fbf4f1b9bb321007c46c14feaf84227`.
- Host endpoint `http://localhost:8093`; container endpoint `http://tei-embedding:80`.
- Reranker `Alibaba-NLP/gte-multilingual-reranker-base`, revision `8215cf04918ba6f7b6a62bb44238ce2953d8831c`, host endpoint `http://localhost:8094`.
- Reranker mặc định giới hạn `2048` batch tokens để Candle warm-up ổn định trong memory limit `4g`; mức này vẫn đủ cho shortlist Phase 3 tối đa `20` candidate.
- Reranker dùng tối đa `8` CPU để giữ warmed latency của cross-encoder trong quality gate; embedding vẫn giới hạn `4` CPU.
- Persistent Docker volume keeps the Hugging Face model cache across restarts.
- Embedding defaults to 4 CPUs/2 GB; reranker defaults to 8 CPUs/4 GB. Override through the uncommitted `.env`.

Do not use `latest`, `main`, a production token or a production endpoint in this local stack.

## Start and verify

```powershell
Copy-Item .\infra\tei\.env.example .\infra\tei\.env
.\infra\tei\scripts\start.ps1
```

The first start downloads the pinned model and can take several minutes. Verify again without restarting:

```powershell
.\infra\tei\scripts\test-infrastructure.ps1
```

Stop without deleting the model cache:

```powershell
.\infra\tei\scripts\stop.ps1
```

## Matching Engine configuration

The `dev` profile currently defaults to `HYBRID` with TEI embedding, attributes, reranker and indexer
enabled. The properties class retains search-disabled/`LEGACY`/`local-onnx` defaults; production does
not explicitly enable semantic search. For a fresh environment, explicitly keep `LEGACY` before
reindex and use `SHADOW` after READY to compare results before serving hybrid:

```powershell
$env:MATERIAL_SEARCH_ENABLED='true'
$env:MATERIAL_SEARCH_EMBEDDING_ENABLED='true'
$env:MATERIAL_SEARCH_EMBEDDING_PROVIDER='tei'
$env:MATERIAL_SEARCH_EMBEDDING_ENDPOINT='http://localhost:8093'
$env:MATERIAL_SEARCH_EMBEDDING_MODEL_ID='intfloat/multilingual-e5-small@919cfbe11fbf4f1b9bb321007c46c14feaf84227'
$env:MATERIAL_SEARCH_MODE='SHADOW'
$env:MATERIAL_SEARCH_ATTRIBUTES_ENABLED='true'
$env:MATERIAL_SEARCH_RERANKER_ENABLED='true'
$env:MATERIAL_SEARCH_RERANKER_ENDPOINT='http://localhost:8094'
```

The Java client adds `query: ` and `passage: ` prefixes before calling `/embed`, sends batches of at most 32, validates vector count/dimension and treats timeout, network, HTTP 408/429/5xx as transient. Search falls back to lexical-only; indexer hands transient failures to its durable Kafka retry pipeline before committing source offsets. Reranker failures preserve the RRF/attribute order and its circuit breaker defaults to a 20-call window, 10 minimum calls, 50% failure rate, 30-second open duration and 3 half-open calls.

Tune only on the dev split, then run the frozen held-out comparison:

```powershell
.\benchmark\scripts\tune-phase3.ps1
.\benchmark\scripts\evaluate-phase3.ps1 -EnforceGate
```

Matching output remains `SUGGESTED` with one Top-1 plus at most four alternatives. Default dev
shortlist is 5, ambiguity margin is 0.01; exact Top-1 and shortlists with fewer than two candidates
skip reranking. Reranking does not introduce confidence-based auto-mapping. TEI failure does not
automatically switch the embedding provider to ONNX.

If TEI is protected later, set `MATERIAL_SEARCH_EMBEDDING_TOKEN` and/or
`MATERIAL_SEARCH_RERANKER_TOKEN`; never commit tokens to `.env`.

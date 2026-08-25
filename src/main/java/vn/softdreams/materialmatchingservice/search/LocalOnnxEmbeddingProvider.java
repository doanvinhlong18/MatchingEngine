package vn.softdreams.materialmatchingservice.search;

import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnExpression("${material-matching.search.embedding.enabled:false} && '${material-matching.search.embedding.provider:local-onnx}' == 'local-onnx'")
public class LocalOnnxEmbeddingProvider implements EmbeddingProvider {
    private final MaterialSearchProperties.Embedding properties;
    private final MeterRegistry meterRegistry;
    private final OrtEnvironment environment;
    private final OrtSession session;
    private final HuggingFaceTokenizer tokenizer;
    private final Semaphore permits;

    public LocalOnnxEmbeddingProvider(MaterialSearchProperties searchProperties, MeterRegistry meterRegistry) {
        this.properties = searchProperties.getEmbedding();
        this.meterRegistry = meterRegistry;
        Path directory = Paths.get(properties.getModelDirectory()).toAbsolutePath().normalize();
        Path model = directory.resolve("model.onnx");
        Path tokenizerFile = directory.resolve("tokenizer.json");
        if (!Files.isRegularFile(model) || !Files.isRegularFile(tokenizerFile)) {
            throw new EmbeddingException(
                "Pinned embedding artifacts are missing at " + directory +
                "; run infra/elasticsearch/scripts/download-model.ps1"
            );
        }
        try {
            this.environment = OrtEnvironment.getEnvironment("material-matching-embedding");
            OrtSession.SessionOptions options = new OrtSession.SessionOptions();
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            options.setIntraOpNumThreads(properties.getIntraOpThreads());
            options.setInterOpNumThreads(1);
            this.session = environment.createSession(model.toString(), options);
            options.close();
            this.tokenizer = HuggingFaceTokenizer.builder()
                .optTokenizerPath(tokenizerFile)
                .optAddSpecialTokens(true)
                .optTruncation(true)
                .optMaxLength(properties.getMaxTokens())
                .optPadding(false)
                .build();
            this.permits = new Semaphore(Math.max(1, properties.getConcurrency()));
            if (!session.getInputNames().contains("input_ids") || !session.getInputNames().contains("attention_mask")) {
                throw new EmbeddingException("Unexpected ONNX inputs: " + session.getInputNames());
            }
        } catch (Exception e) {
            throw e instanceof EmbeddingException ? (EmbeddingException) e : new EmbeddingException("Unable to load local ONNX model", e);
        }
    }

    @Override
    public List<float[]> embedQueries(List<String> texts) {
        return embed(texts, "query: ", "query");
    }

    @Override
    public List<float[]> embedPassages(List<String> texts) {
        return embed(texts, "passage: ", "passage");
    }

    private List<float[]> embed(List<String> texts, String prefix, String kind) {
        if (texts == null || texts.isEmpty()) {
            return new ArrayList<>();
        }
        List<float[]> output = new ArrayList<>(texts.size());
        int batchSize = Math.max(1, properties.getBatchSize());
        for (int from = 0; from < texts.size(); from += batchSize) {
            int to = Math.min(texts.size(), from + batchSize);
            List<String> batch = new ArrayList<>(to - from);
            for (int i = from; i < to; i++) {
                batch.add(prefix + (texts.get(i) == null ? "" : texts.get(i).trim()));
            }
            output.addAll(runBatch(batch, kind));
        }
        return output;
    }

    private List<float[]> runBatch(List<String> texts, String kind) {
        long started = System.nanoTime();
        boolean acquired = false;
        try {
            permits.acquire();
            acquired = true;
            Encoding[] encodings = tokenizer.batchEncode(texts);
            int sequenceLength = 1;
            for (Encoding encoding : encodings) {
                sequenceLength = Math.max(sequenceLength, Math.min(properties.getMaxTokens(), encoding.getIds().length));
            }
            int total = encodings.length * sequenceLength;
            long[] ids = new long[total];
            long[] masks = new long[total];
            long[] typeIds = new long[total];
            for (int row = 0; row < encodings.length; row++) {
                long[] encodedIds = encodings[row].getIds();
                long[] encodedMask = encodings[row].getAttentionMask();
                long[] encodedTypes = encodings[row].getTypeIds();
                int length = Math.min(sequenceLength, encodedIds.length);
                System.arraycopy(encodedIds, 0, ids, row * sequenceLength, length);
                System.arraycopy(encodedMask, 0, masks, row * sequenceLength, Math.min(length, encodedMask.length));
                if (encodedTypes != null) {
                    System.arraycopy(encodedTypes, 0, typeIds, row * sequenceLength, Math.min(length, encodedTypes.length));
                }
            }
            long[] shape = { encodings.length, sequenceLength };
            try (
                OnnxTensor idsTensor = OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), shape);
                OnnxTensor maskTensor = OnnxTensor.createTensor(environment, LongBuffer.wrap(masks), shape);
                OnnxTensor typeTensor = OnnxTensor.createTensor(environment, LongBuffer.wrap(typeIds), shape)
            ) {
                Map<String, OnnxTensor> inputs = new HashMap<>();
                inputs.put("input_ids", idsTensor);
                inputs.put("attention_mask", maskTensor);
                if (session.getInputNames().contains("token_type_ids")) {
                    inputs.put("token_type_ids", typeTensor);
                }
                try (OrtSession.Result result = session.run(inputs)) {
                    OnnxValue value = result.get(0);
                    Object raw = value.getValue();
                    if (!(raw instanceof float[][][])) {
                        throw new EmbeddingException("Expected [batch,sequence,dimension] ONNX output, got " + raw.getClass());
                    }
                    return meanPoolAndNormalize((float[][][]) raw, masks, sequenceLength);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EmbeddingException("Embedding inference interrupted", e);
        } catch (OrtException e) {
            throw new EmbeddingException("ONNX inference failed", e);
        } finally {
            if (acquired) { permits.release(); }
            meterRegistry.timer("material_matching.embedding.inference", "kind", kind)
                .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        }
    }

    static List<float[]> meanPoolAndNormalize(float[][][] hidden, long[] masks, int sequenceLength) {
        List<float[]> result = new ArrayList<>(hidden.length);
        for (int row = 0; row < hidden.length; row++) {
            int dimensions = hidden[row][0].length;
            float[] pooled = new float[dimensions];
            int tokenCount = 0;
            for (int token = 0; token < hidden[row].length; token++) {
                if (masks[row * sequenceLength + token] == 0) { continue; }
                tokenCount++;
                for (int d = 0; d < dimensions; d++) { pooled[d] += hidden[row][token][d]; }
            }
            if (tokenCount == 0) { throw new EmbeddingException("Tokenizer produced no attended tokens"); }
            double norm = 0d;
            for (int d = 0; d < dimensions; d++) {
                pooled[d] /= tokenCount;
                norm += pooled[d] * pooled[d];
            }
            norm = Math.sqrt(norm);
            if (norm == 0d) { throw new EmbeddingException("Embedding norm is zero"); }
            for (int d = 0; d < dimensions; d++) { pooled[d] /= (float) norm; }
            result.add(pooled);
        }
        return result;
    }

    @Override
    public String modelId() { return properties.getModelId(); }

    @Override
    public int dimensions() { return properties.getDimensions(); }

    @PreDestroy
    public void close() {
        try { tokenizer.close(); } catch (Exception ignored) {}
        try { session.close(); } catch (Exception ignored) {}
    }
}

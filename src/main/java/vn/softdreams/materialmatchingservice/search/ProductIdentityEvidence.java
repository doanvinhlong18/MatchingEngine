package vn.softdreams.materialmatchingservice.search;

import java.util.Set;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import vn.softdreams.materialmatchingservice.query.AttributeExtractor;
import vn.softdreams.materialmatchingservice.query.QueryFeatures;
import vn.softdreams.materialmatchingservice.query.QueryNormalizer;

/** Literal identity evidence, not a learned confidence score or a correctness label. */
public final class ProductIdentityEvidence {
    public static final String VERSION = "identity-guard.v2";
    private static final AttributeExtractor EXTRACTOR = new AttributeExtractor();
    private static final QueryNormalizer NORMALIZER = new QueryNormalizer();
    private ProductIdentityEvidence() {}

    public static boolean modelMatches(QueryFeatures query, MaterialSearchDocument document) {
        Set<String> queryCodes = query.getAttributes().getModelCodes();
        if (queryCodes.isEmpty()) { return false; }
        Set<String> nameCodes = EXTRACTOR.modelCodes(document.getMaterialGoodsName());
        // A model in the product name takes precedence over a reused/old internal code.
        if (!nameCodes.isEmpty()) { return queryCodes.stream().anyMatch(nameCodes::contains); }
        String code = NORMALIZER.toLexicalKey(document.getMaterialGoodsCode());
        return !code.isEmpty() && queryCodes.stream().anyMatch(value -> code.equals(NORMALIZER.toLexicalKey(value)));
    }

    public static boolean nameAnchorMatches(QueryFeatures query, MaterialSearchDocument document) {
        String head = NORMALIZER.headPhrase(NORMALIZER.toSemanticText(query.getOriginalText()));
        if (head == null || head.isEmpty()) { return false; }
        String name = NORMALIZER.toUnaccentedLower(NORMALIZER.toSemanticText(document.getMaterialGoodsName()));
        return (" " + name + " ").contains(" " + NORMALIZER.toUnaccentedLower(head) + " ");
    }

    public static boolean isModelOnlyQuery(QueryFeatures query) {
        String text = NORMALIZER.toLexicalKey(query.getOriginalText());
        return query.getAttributes().getModelCodes().stream().anyMatch(code -> text.equals(NORMALIZER.toLexicalKey(code)));
    }

    /** Token order and common warehouse abbreviations may change; all identity tokens remain. */
    public static boolean fullNameMatches(QueryFeatures query, MaterialSearchDocument document) {
        Map<String, Integer> left = nameTokens(query.getOriginalText());
        return !left.isEmpty() && left.equals(nameTokens(document.getMaterialGoodsName()));
    }

    /** Conservative baseline abstention. Missing identity evidence does not become a confident code. */
    public static boolean supportsBaselineSelection(QueryFeatures query, MaterialSearchDocument document) {
        if (fullNameMatches(query, document)) { return true; }
        if (!query.getAttributes().getModelCodes().isEmpty()) {
            return modelMatches(query, document) && (nameAnchorMatches(query, document) || isModelOnlyQuery(query));
        }
        return nameAnchorMatches(query, document);
    }

    private static Map<String, Integer> nameTokens(String text) {
        String normalized = NORMALIZER.toUnaccentedLower(text == null ? "" : text)
            .replaceAll("(?<![a-z0-9])v(?![a-z0-9])", "vien")
            .replaceAll("(?<![a-z0-9])h(?![a-z0-9])", "hop")
            .replaceAll("(?<![a-z0-9])ch(?![a-z0-9])", "chai");
        Map<String, Integer> values = new TreeMap<>();
        Arrays.stream(normalized.split("[^a-z0-9]+"))
            .filter(value -> !value.isEmpty()).forEach(value -> values.merge(value, 1, Integer::sum));
        return values;
    }
}

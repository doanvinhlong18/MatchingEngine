package vn.softdreams.materialmatchingservice.query;

import java.util.List;
import java.util.Map;

/** Output of {@link QueryProcessor} - material-goods-matching-plan.md muc 11. */
public class QueryFeatures {

    private final String originalText;
    private final String semanticText;
    private final String lexicalKey;
    private final String retrievalText;
    private final List<String> tokens;
    private final MaterialAttributes attributes;

    public QueryFeatures(String originalText, String semanticText, String lexicalKey, List<String> tokens, Map<String, String> attributes) {
        this(originalText, semanticText, lexicalKey, semanticText, tokens, MaterialAttributes.empty());
    }

    public QueryFeatures(String originalText, String semanticText, String lexicalKey, String retrievalText,
        List<String> tokens, Map<String, String> attributes) {
        this(originalText, semanticText, lexicalKey, retrievalText, tokens, MaterialAttributes.empty());
    }

    public QueryFeatures(String originalText, String semanticText, String lexicalKey, String retrievalText,
        List<String> tokens, MaterialAttributes attributes) {
        this.originalText = originalText;
        this.semanticText = semanticText;
        this.lexicalKey = lexicalKey;
        this.retrievalText = retrievalText;
        this.tokens = tokens;
        this.attributes = attributes == null ? MaterialAttributes.empty() : attributes;
    }

    public String getOriginalText() {
        return originalText;
    }

    public String getSemanticText() {
        return semanticText;
    }

    public String getLexicalKey() {
        return lexicalKey;
    }

    public String getRetrievalText() { return retrievalText; }

    public List<String> getTokens() {
        return tokens;
    }

    public MaterialAttributes getAttributes() {
        return attributes;
    }
}

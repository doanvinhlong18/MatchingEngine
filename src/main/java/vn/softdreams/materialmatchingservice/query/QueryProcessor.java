package vn.softdreams.materialmatchingservice.query;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Orchestrates muc 11's 5 buoc: Normalize -> AliasExpand -> UnitNormalize -> Tokenize ->
 * ExtractAttributes.
 */
@Component
public class QueryProcessor {

    @Autowired
    private QueryNormalizer queryNormalizer;

    @Autowired
    private AliasExpander aliasExpander;

    @Autowired
    private UnitNormalizer unitNormalizer;

    @Autowired
    private AttributeExtractor attributeExtractor;

    public QueryFeatures process(String rawDescription, UUID companyId) {
        String semanticText = queryNormalizer.toSemanticText(rawDescription);
        String working = queryNormalizer.toUnaccentedLower(semanticText);
        working = aliasExpander.expand(working, companyId);
        working = unitNormalizer.normalize(working);

        List<String> tokens = queryNormalizer.tokenize(working);
        Map<String, String> attributes = attributeExtractor.extract(working);
        String lexicalKey = working.toUpperCase(Locale.ROOT).trim();

        return new QueryFeatures(rawDescription, semanticText, lexicalKey, working, tokens, attributes);
    }
}

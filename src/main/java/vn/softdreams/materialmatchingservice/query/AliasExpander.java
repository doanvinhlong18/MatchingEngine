package vn.softdreams.materialmatchingservice.query;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import vn.softdreams.materialmatchingservice.domain.MaterialAlias;
import vn.softdreams.materialmatchingservice.repository.MaterialAliasRepository;

/**
 * Buoc 2 (material-goods-matching-plan.md muc 11/8.4): thay the alias/viet tat bang gia tri
 * chuan hoa. Alias co the la cum nhieu tu (VD "PHI 10" -> "D10"), nen dung greedy longest-phrase
 * match (uu tien cum dai nhat truoc) thay vi chi thay tung tu rieng le.
 */
@Component
public class AliasExpander {

    private static final int MAX_PHRASE_WORDS = 3;

    @Autowired
    private MaterialAliasRepository materialAliasRepository;

    public String expand(String semanticText, UUID companyId) {
        if (semanticText == null || semanticText.isEmpty()) {
            return semanticText;
        }
        Map<String, String> aliasMap = buildAliasMap(companyId);
        if (aliasMap.isEmpty()) {
            return semanticText;
        }

        String[] words = semanticText.split("\\s+");
        List<String> result = new ArrayList<>();
        int i = 0;
        while (i < words.length) {
            String replacement = null;
            int consumed = 0;
            for (int windowSize = Math.min(MAX_PHRASE_WORDS, words.length - i); windowSize >= 1; windowSize--) {
                String phrase = String.join(" ", java.util.Arrays.asList(words).subList(i, i + windowSize));
                String canonical = aliasMap.get(phrase.toLowerCase(Locale.ROOT));
                if (canonical != null) {
                    replacement = canonical;
                    consumed = windowSize;
                    break;
                }
            }
            if (replacement != null) {
                result.add(replacement);
                i += consumed;
            } else {
                result.add(words[i]);
                i++;
            }
        }
        return String.join(" ", result);
    }

    private Map<String, String> buildAliasMap(UUID companyId) {
        List<MaterialAlias> aliases = materialAliasRepository.findApplicableAliases(companyId);
        Map<String, String> map = new HashMap<>();
        for (MaterialAlias alias : aliases) {
            if (alias.getAlias() != null && alias.getCanonicalValue() != null) {
                map.put(alias.getAlias().trim().toLowerCase(Locale.ROOT), alias.getCanonicalValue());
            }
        }
        return map;
    }
}

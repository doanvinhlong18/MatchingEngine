package vn.softdreams.materialmatchingservice.search;

import java.util.Collections;
import java.util.List;

public class HybridSearchBranches {
    private final List<MaterialSearchHit> lexical;
    private final List<MaterialSearchHit> semantic;
    private final boolean semanticAvailable;

    public HybridSearchBranches(List<MaterialSearchHit> lexical, List<MaterialSearchHit> semantic) {
        this(lexical, semantic, semantic != null && !semantic.isEmpty());
    }

    public HybridSearchBranches(List<MaterialSearchHit> lexical, List<MaterialSearchHit> semantic, boolean semanticAvailable) {
        this.lexical = lexical == null ? Collections.emptyList() : lexical;
        this.semantic = semantic == null ? Collections.emptyList() : semantic;
        this.semanticAvailable = semanticAvailable;
    }

    public List<MaterialSearchHit> getLexical() { return lexical; }
    public List<MaterialSearchHit> getSemantic() { return semantic; }
    public boolean isSemanticAvailable() { return semanticAvailable; }
}

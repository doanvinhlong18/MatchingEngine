package vn.softdreams.materialmatchingservice.search;

import java.util.Collections;
import java.util.List;

public class HybridSearchBranches {
    private final List<MaterialSearchHit> lexical;
    private final List<MaterialSearchHit> semantic;

    public HybridSearchBranches(List<MaterialSearchHit> lexical, List<MaterialSearchHit> semantic) {
        this.lexical = lexical == null ? Collections.emptyList() : lexical;
        this.semantic = semantic == null ? Collections.emptyList() : semantic;
    }

    public List<MaterialSearchHit> getLexical() { return lexical; }
    public List<MaterialSearchHit> getSemantic() { return semantic; }
}

package vn.softdreams.materialmatchingservice.benchmark;

import vn.softdreams.materialmatchingservice.search.MaterialSearchProperties;

/** Optional -Drank.* overrides so benchmark/trace harnesses can A/B ranking settings without code edits. */
final class BenchmarkTuning {
    private BenchmarkTuning() {}

    static void apply(MaterialSearchProperties properties) {
        String value;
        if ((value = System.getProperty("rank.hardPenalty")) != null) { properties.getAttributes().setHardPenalty(Double.parseDouble(value)); }
        if ((value = System.getProperty("rank.rerankerMargin")) != null) { properties.getReranker().setAmbiguityMargin(Double.parseDouble(value)); }
        if ((value = System.getProperty("rank.coverageBoost")) != null) { properties.setLexicalCoverageBoost(Double.parseDouble(value)); }
        if ((value = System.getProperty("rank.accentBoost")) != null) { properties.setLexicalAccentBoost(Double.parseDouble(value)); }
        if ((value = System.getProperty("rank.bigramBoost")) != null) { properties.setLexicalBigramBoost(Double.parseDouble(value)); }
        if ((value = System.getProperty("rank.headBoost")) != null) { properties.setLexicalHeadBoost(Double.parseDouble(value)); }
    }
}

package vn.softdreams.materialmatchingservice.search;

public class MaterialSearchQuery {
    private final String lexicalKey;
    private final String text;
    private final String accentedText;
    private final String headPhrase;
    private final float[] embedding;

    public MaterialSearchQuery(String lexicalKey, String text, float[] embedding) {
        this(lexicalKey, text, null, null, embedding);
    }

    /**
     * @param text         query khong dau, chu thuong (da qua alias/unit) - cho cac truong asciifolding
     * @param accentedText query con dau, chu thuong, NFC - cho cac truong giu dau (materialGoodsName.vi*)
     * @param headPhrase   tu ghep dau tien cua mo ta, con dau (QueryNormalizer.headPhrase)
     */
    public MaterialSearchQuery(String lexicalKey, String text, String accentedText, String headPhrase, float[] embedding) {
        this.lexicalKey = lexicalKey;
        this.text = text;
        this.accentedText = accentedText;
        this.headPhrase = headPhrase;
        this.embedding = embedding;
    }

    public String getLexicalKey() { return lexicalKey; }
    public String getText() { return text; }
    public String getAccentedText() { return accentedText; }
    public String getHeadPhrase() { return headPhrase; }
    public float[] getEmbedding() { return embedding; }
}

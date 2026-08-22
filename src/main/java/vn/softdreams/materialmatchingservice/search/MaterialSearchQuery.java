package vn.softdreams.materialmatchingservice.search;

public class MaterialSearchQuery {
    private final String lexicalKey;
    private final String text;
    private final float[] embedding;

    public MaterialSearchQuery(String lexicalKey, String text, float[] embedding) {
        this.lexicalKey = lexicalKey;
        this.text = text;
        this.embedding = embedding;
    }

    public String getLexicalKey() { return lexicalKey; }
    public String getText() { return text; }
    public float[] getEmbedding() { return embedding; }
}

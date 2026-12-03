package com.ray.sparkecho.server.rag.entity;

/**
 * pgvector 向量召回单条命中记录。
 */
public class ChunkSearchHit {

    private Long cardId;
    private String title;
    private String chunkText;
    private String tagsJson;
    private Integer askCount;
    private double similarity; // 1 - cosine_distance，越接近 1 越相似

    public Long getCardId() { return cardId; }
    public void setCardId(Long cardId) { this.cardId = cardId; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getChunkText() { return chunkText; }
    public void setChunkText(String chunkText) { this.chunkText = chunkText; }
    public String getTagsJson() { return tagsJson; }
    public void setTagsJson(String tagsJson) { this.tagsJson = tagsJson; }
    public Integer getAskCount() { return askCount; }
    public void setAskCount(Integer askCount) { this.askCount = askCount; }
    public double getSimilarity() { return similarity; }
    public void setSimilarity(double similarity) { this.similarity = similarity; }
}

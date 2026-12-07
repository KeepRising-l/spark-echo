package com.ray.sparkecho.server.card;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.llm.LlmClient;
import com.ray.sparkecho.agent.model.LlmResponse;
import com.ray.sparkecho.server.card.dto.CardPatchRequest;
import com.ray.sparkecho.server.card.dto.DomainOverview;
import com.ray.sparkecho.server.card.dto.DomainStat;
import com.ray.sparkecho.server.card.dto.LegacyClassifyResult;
import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import com.ray.sparkecho.server.card.mapper.KnowledgeCardMapper;
import com.ray.sparkecho.server.common.BizException;
import com.ray.sparkecho.server.rag.RagChunkService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CardServiceTest {

    @Test
    void knowledgeDomainsNormalizesCaseAndFallsBackToOther() {
        assertEquals("JVM", KnowledgeDomains.normalizeDomain("jvm"));
        assertEquals("Java并发与JUC", KnowledgeDomains.normalizeDomain(" Java并发与JUC "));
        assertEquals("其他", KnowledgeDomains.normalizeDomain("随便乱编的分类"));
        assertEquals("其他", KnowledgeDomains.normalizeDomain(null));
        assertEquals("MASTERED", KnowledgeDomains.matchMasteryStatus("mastered"));
        assertEquals("LEARNING", KnowledgeDomains.matchMasteryStatus("LEARNING"));
    }

    @Test
    void getDomainOverviewSortsByCanonicalOrderAndAggregatesTotals() {
        KnowledgeCardMapper mapper = mock(KnowledgeCardMapper.class);
        RagChunkService ragChunkService = mock(RagChunkService.class);
        LlmClient llmClient = mock(LlmClient.class);

        when(mapper.countByDomain(1L)).thenReturn(List.of(
                new DomainStat("消息队列", 3, 2, 1, 2),
                new DomainStat("Java并发与JUC", 5, 3, 2, 4),
                new DomainStat("其他", 1, 1, 0, 1)
        ));

        CardService service = new CardService(mapper, ragChunkService, llmClient, new ObjectMapper());
        DomainOverview overview = service.getDomainOverview(1L);

        assertEquals(9, overview.totalCards());
        assertEquals(6, overview.learningCards());
        assertEquals(3, overview.masteredCards());
        assertEquals(7, overview.dueReviewCards());
        assertEquals(List.of("Java并发与JUC", "消息队列", "其他"),
                overview.domains().stream().map(DomainStat::getDomain).toList());
        assertEquals(13, overview.allDomains().size());
    }

    @Test
    void listCardsForwardsDueOnlyAndReviewSortToMapper() {
        KnowledgeCardMapper mapper = mock(KnowledgeCardMapper.class);
        RagChunkService ragChunkService = mock(RagChunkService.class);
        LlmClient llmClient = mock(LlmClient.class);

        when(mapper.listByUser(1L, "", "", true, "review", "", 200, 0)).thenReturn(List.of());

        CardService service = new CardService(mapper, ragChunkService, llmClient, new ObjectMapper());
        service.listCards(1L, null, null, true, "review", "", 1, 200);

        verify(mapper).listByUser(1L, "", "", true, "review", "", 200, 0);
    }

    @Test
    void patchCardUpdatesStatusAndReindexesWhenDomainChanges() {
        KnowledgeCardMapper mapper = mock(KnowledgeCardMapper.class);
        RagChunkService ragChunkService = mock(RagChunkService.class);
        LlmClient llmClient = mock(LlmClient.class);

        KnowledgeCard before = card(10L, "Redisson 看门狗", "其他", "LEARNING");
        KnowledgeCard after = card(10L, "Redisson 看门狗", "Redis与缓存", "MASTERED");
        when(mapper.findByIdAndUserId(1L, 10L)).thenReturn(before, after);

        CardService service = new CardService(mapper, ragChunkService, llmClient, new ObjectMapper());
        KnowledgeCard updated = service.patchCard(1L, 10L, new CardPatchRequest("Redis与缓存", "MASTERED"));

        assertEquals("Redis与缓存", updated.getDomain());
        assertEquals("MASTERED", updated.getMasteryStatus());
        verify(mapper).updateMeta(1L, 10L, "Redis与缓存", "MASTERED");
        verify(ragChunkService).reindexCard(1L, 10L, "Redis与缓存", "Redisson 看门狗", "[]", "summary");
    }

    @Test
    void patchCardRejectsUnknownDomainOrStatus() {
        KnowledgeCardMapper mapper = mock(KnowledgeCardMapper.class);
        RagChunkService ragChunkService = mock(RagChunkService.class);
        LlmClient llmClient = mock(LlmClient.class);

        when(mapper.findByIdAndUserId(1L, 10L)).thenReturn(card(10L, "标题", "JVM", "LEARNING"));
        CardService service = new CardService(mapper, ragChunkService, llmClient, new ObjectMapper());

        assertThrows(BizException.class, () -> service.patchCard(1L, 10L, new CardPatchRequest("无效分类", null)));
        assertThrows(BizException.class, () -> service.patchCard(1L, 10L, new CardPatchRequest(null, "DONE")));
        verify(mapper, never()).updateMeta(eq(1L), eq(10L), anyString(), anyString());
    }

    @Test
    void classifyLegacyCardsParsesFencedJsonAndUpdatesMatchedDomains() {
        KnowledgeCardMapper mapper = mock(KnowledgeCardMapper.class);
        RagChunkService ragChunkService = mock(RagChunkService.class);
        LlmClient stubLlm = (msgs, tools, delta) -> new LlmResponse(
                "```json\n[{\"id\":1,\"domain\":\"MySQL与数据库\"},{\"id\":2,\"domain\":\"其他\"}]\n```",
                List.of(), "stop", 50
        );

        when(mapper.listLegacyUncategorized(1L, 50)).thenReturn(List.of(
                card(1L, "InnoDB MVCC 原理", "其他", "LEARNING"),
                card(2L, "杂记", "其他", "LEARNING")
        ));

        CardService service = new CardService(mapper, ragChunkService, stubLlm, new ObjectMapper());
        LegacyClassifyResult result = service.classifyLegacyCards(1L, 50);

        assertEquals(2, result.totalCandidates());
        assertEquals(1, result.updatedCount());
        assertEquals(1, result.skippedCount());
        assertEquals(1, result.details().size());
        assertEquals("MySQL与数据库", result.details().get(0).domain());

        verify(mapper).updateDomain(1L, 1L, "MySQL与数据库");
        verify(ragChunkService).reindexCard(1L, 1L, "MySQL与数据库", "InnoDB MVCC 原理", "[]", "summary");
        verify(mapper, never()).updateDomain(eq(1L), eq(2L), anyString());
    }

    private static KnowledgeCard card(Long id, String title, String domain, String status) {
        KnowledgeCard c = new KnowledgeCard();
        c.setId(id);
        c.setUserId(1L);
        c.setTitle(title);
        c.setDomain(domain);
        c.setMasteryStatus(status);
        c.setTagsJson("[]");
        c.setSummary("summary");
        return c;
    }
}

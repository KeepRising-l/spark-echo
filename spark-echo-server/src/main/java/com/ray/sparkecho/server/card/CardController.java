package com.ray.sparkecho.server.card;

import com.ray.sparkecho.server.card.dto.CardPatchRequest;
import com.ray.sparkecho.server.card.dto.DomainOverview;
import com.ray.sparkecho.server.card.dto.LegacyClassifyResult;
import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import com.ray.sparkecho.server.common.ApiResponse;
import com.ray.sparkecho.server.common.UserContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 知识卡片、知识体系聚合统计、掌握状态流转与存量归类接口。
 */
@RestController
@RequestMapping("/api/cards")
public class CardController {

    private final CardService cardService;

    public CardController(CardService cardService) {
        this.cardService = cardService;
    }

    @GetMapping("/domains")
    public ApiResponse<DomainOverview> getDomains() {
        return ApiResponse.ok(cardService.getDomainOverview(UserContext.getUserId()));
    }

    @GetMapping
    public ApiResponse<List<KnowledgeCard>> listCards(
            @RequestParam(required = false) String domain,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "false") boolean dueOnly,
            @RequestParam(defaultValue = "ask_count") String sort,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(
                cardService.listCards(UserContext.getUserId(), domain, status, dueOnly, sort, keyword, page, size)
        );
    }

    @GetMapping("/{id}")
    public ApiResponse<KnowledgeCard> getCard(@PathVariable("id") Long cardId) {
        return ApiResponse.ok(cardService.getCard(UserContext.getUserId(), cardId));
    }

    @PatchMapping("/{id}")
    public ApiResponse<KnowledgeCard> patchCard(
            @PathVariable("id") Long cardId,
            @RequestBody CardPatchRequest request
    ) {
        return ApiResponse.ok(cardService.patchCard(UserContext.getUserId(), cardId, request));
    }

    @PostMapping("/classify-legacy")
    public ApiResponse<LegacyClassifyResult> classifyLegacy(
            @RequestParam(defaultValue = "50") int limit
    ) {
        return ApiResponse.ok(cardService.classifyLegacyCards(UserContext.getUserId(), limit));
    }
}

package com.ray.sparkecho.server.card;

import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import com.ray.sparkecho.server.card.mapper.KnowledgeCardMapper;
import com.ray.sparkecho.server.common.ApiResponse;
import com.ray.sparkecho.server.common.BizException;
import com.ray.sparkecho.server.common.UserContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 知识卡片与顽固盲区排行榜接口。
 */
@RestController
@RequestMapping("/api/cards")
public class CardController {

    private final KnowledgeCardMapper cardMapper;

    public CardController(KnowledgeCardMapper cardMapper) {
        this.cardMapper = cardMapper;
    }

    @GetMapping
    public ApiResponse<List<KnowledgeCard>> listCards(
            @RequestParam(defaultValue = "ask_count") String sort,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 50);
        int offset = (safePage - 1) * safeSize;
        String safeKeyword = keyword == null ? "" : keyword.trim();
        return ApiResponse.ok(cardMapper.listByUser(UserContext.getUserId(), sort, safeKeyword, safeSize, offset));
    }

    @GetMapping("/{id}")
    public ApiResponse<KnowledgeCard> getCard(@PathVariable("id") Long cardId) {
        KnowledgeCard card = cardMapper.findByIdAndUserId(UserContext.getUserId(), cardId);
        if (card == null) {
            throw new BizException("CARD_NOT_FOUND", "未找到该知识卡片");
        }
        return ApiResponse.ok(card);
    }
}

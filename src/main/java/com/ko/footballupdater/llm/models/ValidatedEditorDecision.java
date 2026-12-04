package com.ko.footballupdater.llm.models;

import java.util.List;

/**
 * An editor decision for one post that passed validation (or came from the rule-based fallback).
 *
 * @param fallbackReason for rule-based decisions, why the LLM didn't decide (shown to the reviewer), else null
 * @param llmFailed      true when the rule-based decision replaced an LLM call that failed or gave no valid decision,
 *                       false when the LLM wasn't asked (off, over the per-run limit)
 */
public record ValidatedEditorDecision(
        Integer postId,
        boolean include,
        EditorPostType postType,
        List<String> featuredStats,
        String reason,
        boolean fromLlm,
        String fallbackReason,
        boolean llmFailed
) {
    public ValidatedEditorDecision(Integer postId, boolean include, EditorPostType postType, List<String> featuredStats,
                                   String reason, boolean fromLlm) {
        this(postId, include, postType, featuredStats, reason, fromLlm, null, false);
    }
}

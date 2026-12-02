package com.ko.footballupdater.llm;

import com.anthropic.core.ObjectMappers;
import com.anthropic.models.messages.JsonOutputFormat;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * JSON schemas for structured output, derived from the response classes with the Anthropic SDK's public
 * structured output builder, so both LLM clients send the same schema.
 */
public final class JsonSchemas {

    private static final Map<Class<?>, ObjectNode> CACHE = new ConcurrentHashMap<>();

    private JsonSchemas() {
    }

    public static ObjectNode schemaFor(Class<?> type) {
        return CACHE.computeIfAbsent(type, JsonSchemas::build).deepCopy();
    }

    private static ObjectNode build(Class<?> type) {
        // The builder only derives the schema; nothing is sent
        JsonOutputFormat format = MessageCreateParams.builder()
                .model("schema-only")
                .maxTokens(1)
                .addUserMessage("schema-only")
                .outputConfig(type)
                .build()
                .rawParams()
                .outputConfig()
                .flatMap(OutputConfig::format)
                .orElseThrow(() -> new IllegalStateException("No schema derived for " + type.getSimpleName()));
        JsonNode schema = ObjectMappers.jsonMapper().valueToTree(format.schema());
        if (!(schema instanceof ObjectNode objectNode)) {
            throw new IllegalStateException("Schema for " + type.getSimpleName() + " is not an object");
        }
        return objectNode;
    }
}

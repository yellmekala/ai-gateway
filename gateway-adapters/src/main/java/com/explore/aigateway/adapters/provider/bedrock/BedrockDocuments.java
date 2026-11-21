// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.bedrock;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import software.amazon.awssdk.core.SdkNumber;
import software.amazon.awssdk.core.document.Document;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON text to and from the AWS SDK's {@link Document}, which is how Converse carries tool schemas, tool inputs and
 * (here unused) structured tool results (D1.3.1). A private mapper, never the application's.
 * <p>
 * Failures name the problem, never the JSON: the text is a tool argument or schema and may be payload.
 */
final class BedrockDocuments {

    private static final ObjectMapper JSON = new ObjectMapper();

    private BedrockDocuments() {
    }

    static Document fromJson(String json) {
        try {
            return fromNode(JSON.readTree(json));
        } catch (JsonProcessingException e) {
            throw new BedrockRequestNotExpressibleException("tool JSON is not valid JSON");
        }
    }

    static String toJson(Document document) {
        if (document == null) {
            return "{}";
        }
        try {
            return JSON.writeValueAsString(toNode(document));
        } catch (JsonProcessingException e) {
            throw new BedrockResponseException("tool input could not be written as JSON");
        }
    }

    private static Document fromNode(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return Document.fromNull();
        }
        if (node.isObject()) {
            Map<String, Document> map = new LinkedHashMap<>();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                map.put(field.getKey(), fromNode(field.getValue()));
            }
            return Document.fromMap(map);
        }
        if (node.isArray()) {
            List<Document> list = new ArrayList<>();
            node.forEach(item -> list.add(fromNode(item)));
            return Document.fromList(list);
        }
        if (node.isBoolean()) {
            return Document.fromBoolean(node.booleanValue());
        }
        if (node.isNumber()) {
            return Document.fromNumber(SdkNumber.fromString(node.asText()));
        }
        return Document.fromString(node.asText());
    }

    private static JsonNode toNode(Document document) {
        JsonNodeFactory f = JsonNodeFactory.instance;
        if (document == null || document.isNull()) {
            return f.nullNode();
        }
        if (document.isMap()) {
            ObjectNode object = f.objectNode();
            document.asMap().forEach((k, v) -> object.set(k, toNode(v)));
            return object;
        }
        if (document.isList()) {
            ArrayNode array = f.arrayNode();
            document.asList().forEach(v -> array.add(toNode(v)));
            return array;
        }
        if (document.isBoolean()) {
            return f.booleanNode(document.asBoolean());
        }
        if (document.isNumber()) {
            return f.numberNode(document.asNumber().bigDecimalValue());
        }
        return f.textNode(document.asString());
    }
}

package com.yt.ai.domain.order.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.yt.ai.domain.translation.service.Order850Translator;
import java.util.List;
import java.util.Map;

/**
 * Stable immutable order/configuration values. The runtime inherits member type names for source compatibility.
 */
public abstract class Order850Models {

    protected Order850Models() {
    }

    public record Configuration(boolean enabled, String endpoint, String distributorId, String supplierId, String country, String shipVia, String storeName, boolean detailArray, String token, boolean forceBatch, Boolean autoPush) {

        public Configuration(boolean enabled, String endpoint, String distributorId, String supplierId, String country, String shipVia, String storeName, boolean detailArray, String token, boolean forceBatch) {
            this(enabled, endpoint, distributorId, supplierId, country, shipVia, storeName, detailArray, token, forceBatch, null);
        }

        public Configuration(boolean enabled, String endpoint, String distributorId, String supplierId, String country, String shipVia, String storeName, boolean detailArray, String token) {
            this(enabled, endpoint, distributorId, supplierId, country, shipVia, storeName, detailArray, token, false, null);
        }
    }

    public record ConfigurationView(boolean enabled, String endpoint, String distributorId, String supplierId, String country, String shipVia, String storeName, boolean detailArray, boolean tokenConfigured, boolean forceBatch, boolean autoPush) {
    }

    public record HttpNode(boolean enabled, boolean autoPush, String url, String method, String bodyMode, String authType, String authHeader, String username, String secret, Map<String, String> headers, int timeoutMs, String successMode) {
    }

    public record HttpNodeView(boolean enabled, boolean autoPush, String url, String method, String bodyMode, String authType, String authHeader, String username, boolean secretConfigured, Map<String, String> headers, int timeoutMs, String successMode, boolean legacy) {
    }

    public record Source(String id, String partnerCode, String messageId, String status, String detail, String xml, String timestamp) {
    }

    public record Job(String id, String sourceId, String partnerCode, String orderId, String usageIndicator, String payloadHash, JsonNode body, String status, String detail, String timestamp) {
    }

    public record Workflow(String partnerCode, boolean enabled, int revision, List<String> nodes) {
    }

    public record Step(String node, String status, String detail) {
    }

    public record Run(String id, String partnerCode, String messageId, int revision, List<Step> steps, String timestamp) {
    }

    public record RequestSnapshot(String partnerCode, String endpoint, JsonNode body, String timestamp) {
    }

    public record ResponseSnapshot(String partnerCode, Integer httpStatus, String body, boolean truncated, String error, String timestamp) {
    }

    public record MappingSnapshot(String partnerCode, int revision, String sourceXml, String targetXml, boolean exactBody) {
    }

    public record Delivery(boolean success, String detail, boolean uncertain, Integer httpStatus, String responseBody, boolean truncated) {

        public Delivery(boolean success, String detail) {
            this(success, detail, false, null, null, false);
        }

        public Delivery(boolean success, String detail, boolean uncertain) {
            this(success, detail, uncertain, null, null, false);
        }
    }

    public record MappingPreview(String sourceXml, String targetXml, List<Order850Translator.Order> orders, String outputFormat, String output) {

        public MappingPreview(String sourceXml, String targetXml, List<Order850Translator.Order> orders) {
            this(sourceXml, targetXml, orders, "JSON", orders.size() == 1 ? orders.get(0).json().toPrettyString() : orders.toString());
        }
    }

    public record AiMappingSample(String sourceXml, String currentJson, int transactions) {
    }
}

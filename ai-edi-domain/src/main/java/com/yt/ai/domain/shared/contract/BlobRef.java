package com.yt.ai.domain.shared.contract;

import java.util.regex.Pattern;

/**
 * 大文件、报文与快照的不可变流式存储引用。
 * 节点与跨模块编排仅传递本引用与摘要元数据，禁止将整份原始报文载入内存或序列化为 JSON。
 */
public record BlobRef(
        String storageBackend,
        String objectKey,
        String sha256,
        long byteSize,
        String contentType) {

    private static final Pattern SHA256_LOWER_HEX = Pattern.compile("^[0-9a-f]{64}$");

    public BlobRef {
        requireNonBlank(storageBackend, "storageBackend");
        requireNonBlank(objectKey, "objectKey");
        requireNonBlank(sha256, "sha256");
        requireNonBlank(contentType, "contentType");
        // 强制规范化为小写 64 位十六进制摘要，确保跨存储后端与缓存键比较确定性。
        if (!SHA256_LOWER_HEX.matcher(sha256).matches()) {
            throw new IllegalArgumentException("sha256 must be a 64-character lowercase hex string");
        }
        if (byteSize < 0) {
            throw new IllegalArgumentException("byteSize must be >= 0");
        }
    }

    private static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}

package com.yt.ai.domain.storage;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;

/**
 * 统一二进制与大文件对象存储端口。
 * 默认使用本地文件系统适配器（{@code LocalFsBlobStore}），集群模式可无缝替换为 S3/OSS 适配器。
 */
public interface BlobStoragePort {

    record BlobStat(String key, long bytes, String sha256) {}

    BlobStat put(String key, InputStream data, long contentLength) throws IOException;

    InputStream open(String key) throws IOException;

    boolean exists(String key);

    boolean delete(String key) throws IOException;

    Optional<BlobStat> stat(String key) throws IOException;
}

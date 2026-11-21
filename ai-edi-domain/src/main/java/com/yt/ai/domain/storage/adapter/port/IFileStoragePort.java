package com.yt.ai.domain.storage.adapter.port;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;

/**
 * 原始报文与大文件存储（NAS / MinIO）。数据库只保存返回的相对路径。
 * 所有方法都以流为单位，不允许把整份文件读入内存。
 */
public interface IFileStoragePort {

    /**
     * @param category 目录分类，如 as2/raw、x12/in、x12/out、inventory
     * @param fileName 建议文件名，实现可加日期目录前缀保证唯一
     * @return 存储相对路径
     */
    String store(String category, String fileName, InputStream content) throws IOException;

    /** 创建本地临时文件供 StAEDI 等写入方使用，写完后调用 {@link #commit} 转存并删除临时文件。 */
    Path createTempFile(String prefix) throws IOException;

    String commit(String category, String fileName, Path tempFile) throws IOException;

    InputStream open(String path) throws IOException;

    long size(String path) throws IOException;

    boolean exists(String path);

    void delete(String path) throws IOException;
}

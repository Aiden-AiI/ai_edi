package com.yt.ai.cases.inbound;

import com.yt.ai.domain.partner.adapter.repository.IPartnerRepository;
import com.yt.ai.domain.partner.model.entity.PartnerEntity;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 扫描影子收件目录 {@code {inbox}/{partnerCode}/*.x12}，走与 HTTP 入站相同的编排。
 * 处理后的文件移到 processed / failed，避免重复消费。
 */
@Slf4j
@Service
public class ShadowInboxService {

    private final IInboundMessageService inboundMessageService;

    private final IPartnerRepository partnerRepository;

    private final Path inboxRoot;

    @Autowired
    public ShadowInboxService(IInboundMessageService inboundMessageService, IPartnerRepository partnerRepository, InboxSettings settings) {
        this(inboundMessageService, partnerRepository, settings.getInbox());
    }

    public ShadowInboxService(IInboundMessageService inboundMessageService, IPartnerRepository partnerRepository, String inboxRoot) {
        this.inboundMessageService = inboundMessageService;
        this.partnerRepository = partnerRepository;
        this.inboxRoot = Path.of(inboxRoot).toAbsolutePath().normalize();
    }

    public int scan() {
        if (!Files.isDirectory(inboxRoot)) {
            return 0;
        }
        int processed = 0;
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(inboxRoot, Files::isDirectory)) {
            for (Path dir : dirs) {
                String partnerCode = dir.getFileName().toString();
                if ("processed".equalsIgnoreCase(partnerCode) || "failed".equalsIgnoreCase(partnerCode)) {
                    continue;
                }
                processed += scanPartner(partnerCode, dir);
            }
        } catch (IOException ex) {
            log.warn("shadow inbox scan failed root={}", inboxRoot, ex);
        }
        return processed;
    }

    private int scanPartner(String partnerCode, Path dir) {
        if (partnerRepository.findByCode(partnerCode).filter(PartnerEntity::isEnabled).isEmpty()) {
            log.debug("skip inbox dir without enabled partner code={}", partnerCode);
            return 0;
        }
        int count = 0;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, this::isDropFile)) {
            for (Path file : files) {
                if (ingestOne(partnerCode, file)) {
                    count++;
                }
            }
        } catch (IOException ex) {
            log.warn("shadow inbox partner scan failed code={}", partnerCode, ex);
        }
        return count;
    }

    private boolean ingestOne(String partnerCode, Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            inboundMessageService.ingestX12(partnerCode, in, null);
            moveTo(file, file.getParent().resolve("processed"));
            return true;
        } catch (Exception ex) {
            log.warn("shadow inbox ingest failed partner={} file={}", partnerCode, file.getFileName(), ex);
            try {
                moveTo(file, file.getParent().resolve("failed"));
            } catch (IOException moveEx) {
                log.warn("shadow inbox move to failed dir failed file={}", file, moveEx);
            }
            return false;
        }
    }

    private boolean isDropFile(Path path) {
        if (!Files.isRegularFile(path)) {
            return false;
        }
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".x12") || name.endsWith(".edi") || name.endsWith(".txt");
    }

    private static void moveTo(Path file, Path dir) throws IOException {
        Files.createDirectories(dir);
        Files.move(file, dir.resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
    }
}

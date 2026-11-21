package com.yt.ai.inventory846;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository.Artifact;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository.Job;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.domain.workflow.adapter.repository.IWorkflowRepository;
import com.yt.ai.infrastructure.storage.Inventory846Files;
import com.yt.ai.inventory846.Inventory846Service.Snapshot;
import com.yt.ai.types.enums.EdiEnum;
import com.yt.ai.workflow.WorkflowPortArchive;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDate;
import java.util.List;

/** Short database transactions called through a separate Spring proxy; upload IO remains outside. */
@Service
public class Inventory846ReceivePersistence {
    private final IInventory846Repository repository;
    private final Inventory846Files files;
    private final PartnerConfigurationService partners;
    private final ITranslationService translation;
    private final IWorkflowRepository workflows;
    private final WorkflowPortArchive archive;
    private final ObjectMapper json;

    public Inventory846ReceivePersistence(IInventory846Repository repository, Inventory846Files files,
            PartnerConfigurationService partners, ITranslationService translation, IWorkflowRepository workflows,
            WorkflowPortArchive archive, ObjectMapper json) {
        this.repository = repository;
        this.files = files;
        this.partners = partners;
        this.translation = translation;
        this.workflows = workflows;
        this.archive = archive;
        this.json = json;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void verifyEnabled(String partner) {
        requireEnabled(partner);
    }

    public void requireEnabled(String partner) {
        partners.get(partner);
        var c = repository.configuration(partner);
        var design = workflows.get(partner, "846");
        if (!partners.get(partner).isEnabled()
                || !c.installed()
                || !c.enabled()
                || !c.webhookEnabled()
                || design == null
                || design.published() == null)
            throw new IllegalArgumentException("伙伴、846工作流或Webhook未启用");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public Job persistReceived(String partner, String filename, String key, String id, Artifact csv)
            throws Exception {
        requireEnabled(partner); // Workflow/configuration may change during the upload.
        partners.get(partner);
        var c = repository.configuration(partner);
        var envelope = translation.wrapOutbound(partners.get(partner), EdiEnum.DocType.INVENTORY_846, List.of());
        var context = archive.context(partner, "846", id, filename);
        var snapshot = new Snapshot(c.profile(), envelope, context, LocalDate.now().toString(), c.autoSend());
        long now = System.currentTimeMillis();
        var candidate = new Job(id, partner, filename, key, csv.sha256(), csv.bytes(), "RECEIVED", 0,
                "文件已完整保存，等待异步转换", null, now, now, json.writeValueAsString(snapshot));
        var job = repository.createOrGet(candidate);
        if (!job.id().equals(id)) {
            if (!job.sha256().equals(candidate.sha256()) || !job.filename().equals(filename))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "同一幂等键已有不同文件，未覆盖或发送");
            return job;
        }
        files.save(csv);
        archive.captureFile(context, "WEBHOOK", "INPUT", "file", "CSV", "RECEIVED", csv);
        archive.captureFile(context, "WEBHOOK", "OUTPUT", "file", "CSV", "ACCEPTED", csv);
        return job;
    }

}

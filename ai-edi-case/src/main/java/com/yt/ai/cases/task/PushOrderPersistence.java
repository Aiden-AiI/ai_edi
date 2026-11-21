package com.yt.ai.cases.task;

import com.yt.ai.domain.document.adapter.repository.IDocumentRepository;
import com.yt.ai.domain.document.model.entity.DocumentEntity;
import com.yt.ai.domain.monitor.adapter.repository.IMessageRepository;
import com.yt.ai.domain.task.adapter.repository.ITaskRepository;
import com.yt.ai.domain.task.model.entity.TaskEntity;
import com.yt.ai.types.enums.EdiEnum;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Short owner-fenced delivery persistence; the platform call is completed before entering. */
@Service
public class PushOrderPersistence {
    private final IDocumentRepository documents;
    private final IMessageRepository messages;
    private final ITaskRepository tasks;

    /** Compatibility for standalone handler tests that do not run a task queue or transaction proxy. */
    PushOrderPersistence(IDocumentRepository documents, IMessageRepository messages) {
        this(documents, messages, null);
    }
    @Autowired
    public PushOrderPersistence(IDocumentRepository documents, IMessageRepository messages, ITaskRepository tasks) {
        this.documents=documents; this.messages=messages; this.tasks=tasks;
    }

    @Transactional(rollbackFor = Exception.class)
    public void commit(TaskEntity task, DocumentEntity document, Long messageId, String platformRef) {
        if (tasks != null && !tasks.lockOwnedTask(task.getId(), task.getOwner())) {
            throw new IllegalStateException("Platform reply arrived after task ownership or lease changed; verify delivery");
        }
        document.setPlatformRef(platformRef);
        document.setStatus(EdiEnum.DocumentStatus.PUSHED);
        documents.save(document);
        if (messageId != null) messages.appendLog(messageId, "PLATFORM_PUSHED", "OK", platformRef);
    }
}

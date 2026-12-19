package com.yt.ai.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.domain.as2.adapter.repository.IAs2ExchangeRepository;
import com.yt.ai.domain.inventory846.adapter.repository.IInventory846Repository;
import com.yt.ai.infrastructure.adapter.repository.As2ExchangeRepository;
import com.yt.ai.infrastructure.dao.AiUsageMapper;
import com.yt.ai.infrastructure.dao.AlertMapper;
import com.yt.ai.infrastructure.dao.ArchiveMapper;
import com.yt.ai.infrastructure.dao.As2AsyncMdnMapper;
import com.yt.ai.infrastructure.dao.CustomReconcileMapper;
import com.yt.ai.infrastructure.dao.DataGovernanceMapper;
import com.yt.ai.infrastructure.dao.DocumentReconcileMapper;
import com.yt.ai.infrastructure.dao.ExceptionHubMapper;
import com.yt.ai.infrastructure.dao.GovernanceMapper;
import com.yt.ai.infrastructure.dao.Inventory846GateMapper;
import com.yt.ai.infrastructure.dao.Inventory846ImapMapper;
import com.yt.ai.infrastructure.dao.Inventory846Mapper;
import com.yt.ai.infrastructure.dao.Invoice810Mapper;
import com.yt.ai.infrastructure.dao.Ma1FoundationMapper;
import com.yt.ai.infrastructure.dao.MetricsRollupMapper;
import com.yt.ai.infrastructure.dao.OpsCommandMapper;
import com.yt.ai.infrastructure.dao.OpsWorkItemMapper;
import com.yt.ai.infrastructure.dao.Order850Mapper;
import com.yt.ai.infrastructure.dao.Order855Mapper;
import com.yt.ai.infrastructure.dao.Order856Mapper;
import com.yt.ai.infrastructure.dao.P1PlatformMapper;
import com.yt.ai.infrastructure.dao.P2AiMapper;
import com.yt.ai.infrastructure.dao.PartnerGuideMapper;
import com.yt.ai.infrastructure.dao.SchemaGuard;
import com.yt.ai.infrastructure.dao.WebhookMapper;
import com.yt.ai.infrastructure.dao.WorkflowMapper;
import com.yt.ai.infrastructure.dao.WorkflowMappingMapper;
import com.yt.ai.infrastructure.dao.WorkflowPortLogMapper;
import com.yt.ai.infrastructure.storage.Inventory846Files;
import com.yt.ai.infrastructure.storage.WorkflowPayloadFiles;
import java.io.IOException;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;

/** Composition root: infrastructure construction is kept out of business services. */
@Configuration
public class PersistenceConfiguration {
    @Bean public ArchiveMapper archiveMapper(DataSource source,Order850Mapper orders,WorkflowPortLogMapper ports,Order855Mapper confirmations,Order856Mapper shipments,Inventory846Mapper inventory) {
        return new ArchiveMapper(source);
    }
    @Bean public WorkflowPayloadFiles workflowPayloadFiles(As2Settings settings) {
        return new WorkflowPayloadFiles(Path.of(settings.getDataDir()));
    }
    @Bean public Inventory846Files inventory846Files(As2Settings settings,IInventory846Repository repository) throws IOException {
        return new Inventory846Files(Path.of(settings.getDataDir()),repository);
    }
    @Bean public Inventory846Mapper inventory846Mapper(DataSource source,ObjectMapper json,OrderWorkerSettings settings) {
        return new Inventory846Mapper(source,json,settings.isSchemaInitEnabled());
    }
    @Bean
    public WorkflowPortLogMapper workflowPortLogMapper(DataSource source, OrderWorkerSettings settings) {
        return new WorkflowPortLogMapper(source, settings.isSchemaInitEnabled());
    }
    @Bean
    public IAs2ExchangeRepository as2ExchangeRepository(ObjectMapper json, As2Settings settings) {
        return standaloneAs2ExchangeRepository(settings.getDataDir(), json);
    }
    /** Composition for standalone runtimes; retains the same private file archive as Spring wiring. */
    public static IAs2ExchangeRepository standaloneAs2ExchangeRepository(String directory, ObjectMapper json) {
        return new As2ExchangeRepository(Path.of(directory), json);
    }
    @Bean
    public WebhookMapper webhookMapper(DataSource source,ObjectMapper json,OrderWorkerSettings settings) {
        return new WebhookMapper(source,json,settings.isSchemaInitEnabled());
    }
    @Bean
    public WorkflowMappingMapper workflowMappingMapper(DataSource source, ObjectMapper json, OrderWorkerSettings settings) {
        return new WorkflowMappingMapper(source, json, settings.isSchemaInitEnabled());
    }
    @Bean
    public Order856Mapper order856Mapper(DataSource source, OrderWorkerSettings settings) {
        return new Order856Mapper(source, settings.isSchemaInitEnabled());
    }
    @Bean
    public Order855Mapper order855Mapper(DataSource source, OrderWorkerSettings settings) {
        return new Order855Mapper(source, settings.isSchemaInitEnabled());
    }
    @Bean
    public WorkflowMapper workflowMapper(DataSource source, ObjectMapper json, OrderWorkerSettings settings) {
        return new WorkflowMapper(source, json, settings.isSchemaInitEnabled());
    }
    @Bean
    public Order850Mapper order850Mapper(DataSource source, ObjectMapper json, OrderWorkerSettings settings) {
        return new Order850Mapper(source, json, settings.isSchemaInitEnabled());
    }
    @Bean
    public GovernanceMapper governanceMapper(DataSource source, OrderWorkerSettings settings) {
        return new GovernanceMapper(source, settings.isSchemaInitEnabled());
    }
    @Bean
    public AiUsageMapper aiUsageMapper(DataSource source, OrderWorkerSettings settings) {
        return new AiUsageMapper(source, settings.isSchemaInitEnabled());
    }
    @Bean
    public AlertMapper alertMapper(DataSource source, OrderWorkerSettings settings) {
        return new AlertMapper(source, settings.isSchemaInitEnabled());
    }
    @Bean
    public ExceptionHubMapper exceptionHubMapper(DataSource source, OrderWorkerSettings settings) {
        return new ExceptionHubMapper(source, settings.isSchemaInitEnabled());
    }
    @Bean
    public Inventory846GateMapper inventory846GateMapper(DataSource source, ObjectMapper json, OrderWorkerSettings settings) {
        return new Inventory846GateMapper(source, json, settings.isSchemaInitEnabled());
    }
    @Bean
    public DataGovernanceMapper dataGovernanceMapper(DataSource source, ObjectMapper json, OrderWorkerSettings settings) {
        return new DataGovernanceMapper(source, json, settings.isSchemaInitEnabled());
    }
    @Bean
    public PartnerGuideMapper partnerGuideMapper(DataSource source, ObjectMapper json, OrderWorkerSettings settings) {
        return new PartnerGuideMapper(source, json, settings.isSchemaInitEnabled());
    }
    @Bean
    public As2AsyncMdnMapper as2AsyncMdnMapper(DataSource source, ObjectMapper json, OrderWorkerSettings settings) {
        return new As2AsyncMdnMapper(source, json, settings.isSchemaInitEnabled());
    }
    @Bean
    public Invoice810Mapper invoice810Mapper(DataSource source, OrderWorkerSettings settings) {
        return new Invoice810Mapper(source, settings.isSchemaInitEnabled());
    }
    @Bean
    public Inventory846ImapMapper inventory846ImapMapper(DataSource source, ObjectMapper json, OrderWorkerSettings settings) {
        return new Inventory846ImapMapper(source, json, settings.isSchemaInitEnabled());
    }
    @Bean
    public DocumentReconcileMapper documentReconcileMapper(DataSource source, ObjectMapper json, OrderWorkerSettings settings) {
        return new DocumentReconcileMapper(source, json, settings.isSchemaInitEnabled());
    }
    @Bean
    public P1PlatformMapper p1PlatformMapper(DataSource source, OrderWorkerSettings settings) {
        return new P1PlatformMapper(source, settings.isSchemaInitEnabled());
    }
    @Bean
    public MetricsRollupMapper metricsRollupMapper(DataSource source, OrderWorkerSettings settings) {
        return new MetricsRollupMapper(source, settings.isSchemaInitEnabled());
    }
    @Bean
    public P2AiMapper p2AiMapper(DataSource source, ObjectMapper json, OrderWorkerSettings settings) {
        return new P2AiMapper(source, json, settings.isSchemaInitEnabled());
    }
    @Bean
    public Ma1FoundationMapper ma1FoundationMapper(DataSource source, OrderWorkerSettings settings) {
        return new Ma1FoundationMapper(source, settings.isSchemaInitEnabled());
    }
    @Bean
    @DependsOn("ma1FoundationMapper")
    public OpsWorkItemMapper opsWorkItemMapper(DataSource source) {
        return new OpsWorkItemMapper(source);
    }
    @Bean
    @DependsOn("ma1FoundationMapper")
    public OpsCommandMapper opsCommandMapper(DataSource source) {
        return new OpsCommandMapper(source);
    }
    @Bean
    @DependsOn({"ma1FoundationMapper", "order850Mapper"})
    public CustomReconcileMapper customReconcileMapper(DataSource source, OrderWorkerSettings settings) {
        return new CustomReconcileMapper(source, settings.isSchemaInitEnabled());
    }
    @Bean
    @DependsOn({"ma1FoundationMapper","customReconcileMapper","order850Mapper","order855Mapper","order856Mapper","invoice810Mapper","inventory846Mapper","inventory846ImapMapper","documentReconcileMapper","p1PlatformMapper","metricsRollupMapper","p2AiMapper","webhookMapper","workflowMapper","workflowMappingMapper","workflowPortLogMapper","governanceMapper","aiUsageMapper","alertMapper","exceptionHubMapper","inventory846GateMapper","dataGovernanceMapper","partnerGuideMapper","as2AsyncMdnMapper"})
    public SchemaGuard schemaGuard(DataSource source, OrderWorkerSettings settings) {
        return new SchemaGuard(source, settings.isSchemaGuardEnabled());
    }
}

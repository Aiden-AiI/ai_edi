package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.config.As2Settings;
import com.yt.ai.domain.mapping.adapter.repository.IWorkflowMappingRepository;
import com.yt.ai.domain.partner.service.PartnerConfigurationService;
import com.yt.ai.domain.translation.service.ITranslationService;
import com.yt.ai.infrastructure.adapter.repository.*;
import com.yt.ai.infrastructure.dao.*;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.net.http.HttpClient;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

/** Test composition root. Production application services only receive domain repository ports. */
final class PersistenceTestSupport {
    private PersistenceTestSupport() {}
    static IWorkflowMappingRepository mappings(DataSource source, ObjectMapper json) {
        return new WorkflowMappingRepository(new WorkflowMappingMapper(source, json, true));
    }
    static Order850Database orderDatabase(DataSource source, ObjectMapper json) {
        return new Order850Database(new Order850Repository(new Order850Mapper(source,json,true)));
    }
    static AiEvidenceRepository evidence(DataSource source, ObjectMapper json, Order850Database initialized, String directory) {
        var records=new AiRecordRepository(new AiRecordMapper(source));
        var settings=new As2Settings();settings.setDataDir(directory);
        return new AiEvidenceRepository(records,new ActivityEvidenceRepository(new ActivityEvidenceMapper(source)),
                new EventIndexRepository(new As2EventIndexMapper(source)),json,initialized,new AiTaskRecoveryService(records,json),settings);
    }
    static As2EventIndex eventIndex(DataSource source, ObjectMapper json, As2FileStore files) {
        return new As2EventIndex(new EventIndexRepository(new As2EventIndexMapper(source)),json,files);
    }
    static X12ProtocolStore x12Protocol(PartnerConfigurationService partners, DataSource source, ITranslationService translation, Order850Database initialized) {
        return new X12ProtocolStore(partners,new X12ProtocolRepository(new X12ProtocolMapper(source)),translation,initialized);
    }
    static X12Runtime x12Runtime(PartnerConfigurationService partners, DataSource source, ObjectMapper json, As2Runtime as2,
                                ITranslationService translation, Order850Database initialized, X12ProtocolStore protocol, String directory) {
        return new X12Runtime(partners,new X12ProtocolRepository(new X12ProtocolMapper(source)),json,as2,translation,initialized,protocol,directory);
    }
    static OpenObserveLogService logs(AiEvidenceRepository records, AiSecretVault vault, ObjectMapper json) {
        return new OpenObserveLogService(records,vault,json,new OpenObserveLogMapper());
    }
    static OpenObserveLogService logs(AiEvidenceRepository records, AiSecretVault vault, ObjectMapper json, HttpClient client) {
        return new OpenObserveLogService(records,vault,json,client,new OpenObserveLogMapper());
    }
    /** Physical lease assertions deliberately inspect the persistence adapter, not application fields. */
    static JdbcTemplate jdbc(Order850Database database) {
        var repository=ReflectionTestUtils.getField(database,"repository");
        var mapper=ReflectionTestUtils.getField(repository,"mapper");
        return (JdbcTemplate)ReflectionTestUtils.getField(mapper,"jdbc");
    }
}

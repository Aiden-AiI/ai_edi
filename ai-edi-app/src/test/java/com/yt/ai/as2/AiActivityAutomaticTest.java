package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiActivityAutomaticTest {
    @TempDir Path dir;
    AiEvidenceRepository store;
    AiActivityService service;
    AiModelService model;
    IncidentAiService settings;
    final AiEvidenceRepository.Scope scope = new AiEvidenceRepository.Scope("", 0, 0, "", "", 1, 20);

    @BeforeEach void setup() throws Exception {
        var json = new ObjectMapper();
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var db = PersistenceTestSupport.orderDatabase(ds, json);
        store = PersistenceTestSupport.evidence(ds, json, db, dir.toString());
        model = mock(AiModelService.class);
        settings = mock(IncidentAiService.class);
        service = spy(new AiActivityService(store, db, model, mock(OpenObserveLogService.class)));
        service.attachAutomatic(settings);
        when(settings.view(null)).thenReturn(new IncidentAiService.View(true, false, "", "", List.of()));
        when(model.view()).thenReturn(view(1, true, true));
        when(model.taskView()).thenAnswer(call -> model.view());
        facts(1, 0, 0);
        doAnswer(call -> {
            var s = (AiEvidenceRepository.Scope) call.getArgument(0);
            var a = new AiActivityService.Analysis(UUID.randomUUID().toString(), "COMPLETED", s,
                    "", "", Instant.now().toString(), List.of());
            store.put("ANALYSIS", a.id(), "", a);
            return a;
        }).when(service).start(any());
    }

    @AfterEach void close() { service.stop(); }

    AiModelService.View view(int revision, boolean enabled, boolean key) {
        return new AiModelService.View(revision, enabled, "OPENAI", "https://example.com",
                "/chat/completions", "test", 512000, 65536, 0.1, 1, 120000, key, "SAVED");
    }

    void facts(long total, long errors, long unknown) {
        doReturn(new AiEvidenceRepository.Activity(scope, true, "", total, total, 0, 0,
                errors, unknown, Map.of("RECEIVED", total), List.of(), List.of(), List.of()))
                .when(service).activity(any());
    }

    void previous(String status, long ageMillis) {
        service.automatic();
        var prior = store.get("AUTOMATIC", "recent-activity", AiActivityService.Automatic.class);
        var a = service.get(prior.analysisId());
        store.put("ANALYSIS", a.id(), "", new AiActivityService.Analysis(a.id(), status, a.scope(),
                "", "", Instant.ofEpochMilli(System.currentTimeMillis() - ageMillis).toString(), List.of()));
        clearInvocations(service);
    }

    @Test void firstScanUsesGlobalLastDayScopeAndStoresFingerprint() {
        service.automatic();
        var capture = ArgumentCaptor.forClass(AiEvidenceRepository.Scope.class);
        verify(service).start(capture.capture());
        var s = capture.getValue();
        assertEquals(86400000, s.end() - s.start());
        assertEquals("", s.partner());
        assertEquals(1, s.page());
        assertEquals(20, s.size());
        var automatic = store.get("AUTOMATIC", "recent-activity", AiActivityService.Automatic.class);
        assertNotNull(automatic);
        assertEquals("COMPLETED", service.get(automatic.analysisId()).status());
        assertFalse(automatic.fingerprint().isBlank());
    }

    @ParameterizedTest @CsvSource({"false,true", "true,false"})
    void unavailableModelSkipsScan(boolean enabled, boolean key) throws Exception {
        when(model.view()).thenReturn(view(1, enabled, key));
        service.automatic();
        verify(service, never()).activity(any());
        verify(service, never()).start(any());
    }

    @Test void disabledAutomaticSkipsModelLookup() throws Exception {
        when(settings.view(null)).thenReturn(new IncidentAiService.View(false, false, "", "", List.of()));
        service.automatic();
        verify(model, never()).view();
        verify(service, never()).start(any());
    }

    @ParameterizedTest @CsvSource({"0,0,0,false", "0,1,0,true", "0,0,1,true"})
    void emptyActivityRequiresAllThreeCountersToBeZero(long total, long errors, long unknown, boolean starts) {
        facts(total, errors, unknown);
        service.automatic();
        verify(service, times(starts ? 1 : 0)).start(any());
    }

    @ParameterizedTest @CsvSource({
            "QUEUED,3600000,true", "RUNNING,3600000,true",
            "COMPLETED,60000,true", "ERROR,60000,true",
            "COMPLETED,600000,true", "ERROR,600000,true",
            "COMPLETED,1860000,false", "ERROR,1860000,false",
            "COMPLETED,-60000,true"})
    void unchangedActivityHonorsRunningCooldownAndThirtyMinuteWindow(String status, long age, boolean skips) {
        previous(status, age);
        service.automatic();
        verify(service, times(skips ? 0 : 1)).start(any());
    }

    @ParameterizedTest @CsvSource({"60000,true", "600000,false"})
    void changedActivityStillHonorsFiveMinuteCooldown(long age, boolean skips) {
        previous("COMPLETED", age);
        facts(2, 0, 0);
        service.automatic();
        verify(service, times(skips ? 0 : 1)).start(any());
    }

    @Test void modelRevisionChangeInvalidatesFingerprintAfterCooldown() throws Exception {
        previous("COMPLETED", 600000);
        when(model.view()).thenReturn(view(2, true, true));
        service.automatic();
        verify(service).start(any());
    }

    @Test void activityRoleModelChangeInvalidatesFingerprintAfterCooldown() throws Exception {
        previous("COMPLETED", 600000);
        when(model.taskView()).thenReturn(new AiModelService.View(1,true,"OPENAI","https://example.com",
                "/chat/completions","activity-new",512000,65536,0.1,1,120000,true,"ROLE"));
        service.automatic();
        verify(service).start(any());
    }

    @Test void missingPriorAnalysisIsContainedWithoutCreatingAnotherTask() {
        store.put("AUTOMATIC", "recent-activity", "", new AiActivityService.Automatic("old", "missing"));
        assertDoesNotThrow(service::automatic);
        verify(service, never()).start(any());
    }
    @ParameterizedTest @CsvSource({
            "299999,false,true", "300000,false,false", "300001,false,false",
            "1799999,true,true", "1800000,true,false", "1800001,true,false"})
    void exactCooldownBoundaries(long age, boolean sameFingerprint, boolean skips) {
        long now = 2000000;
        var prior = new AiActivityService.Automatic("original", "id");
        var previous = new AiActivityService.Analysis("id", "COMPLETED", scope, "", "",
                Instant.ofEpochMilli(now - age).toString(), List.of());
        assertEquals(skips, AiActivityService.shouldSkipAutomatic(prior, previous,
                sameFingerprint ? "original" : "changed", now));
    }

}

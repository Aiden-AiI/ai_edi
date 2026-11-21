package com.yt.ai.as2;
import com.yt.ai.archive.*;
import com.yt.ai.domain.archive.adapter.repository.IArchiveRepository;
import org.junit.jupiter.api.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
class ArchiveApiTest {
    IArchiveRepository repository;ArchiveService service;MockMvc mvc;
    @BeforeEach void setup(){
        repository=mock(IArchiveRepository.class);service=new ArchiveService(repository);
        when(repository.status(anyLong())).thenReturn(new IArchiveRepository.Status(new IArchiveRepository.Policy(false,90,100,60000,365,0),false,0,0,0,0,0,""));
        mvc=MockMvcBuilders.standaloneSetup(new ArchiveController(service)).addFilters(new AdminAccessFilter("test-token-with-at-least-24-characters")).build();
    }
    @AfterEach void close(){service.close();}
    @Test void unauthorizedMutationIsRejected() throws Exception {
        mvc.perform(post("/api/admin/edi/archive/run").contentType("application/json").content("{\"confirmed\":true}"))
            .andExpect(status().isForbidden());verify(repository,never()).claim(anyString(),anyLong(),anyBoolean());
    }
    @Test void confirmationAndSameOriginAreRequired() throws Exception {
        mvc.perform(post("/api/admin/edi/archive/run").header("Authorization","Bearer test-token-with-at-least-24-characters").contentType("application/json").content("{\"confirmed\":false}"))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/edi/archive/run").header("Authorization","Bearer test-token-with-at-least-24-characters").header("Origin","http://different.example").header("Host","localhost").contentType("application/json").content("{\"confirmed\":true}"))
            .andExpect(status().isForbidden());verify(repository,never()).claim(anyString(),anyLong(),anyBoolean());
    }
    @Test void versionConflictKeepsSettingsAndDoesNotStartWorker() throws Exception {
        when(repository.save(any())).thenThrow(new IArchiveRepository.PolicyConflict());
        mvc.perform(put("/api/admin/edi/archive").header("Authorization","Bearer test-token-with-at-least-24-characters").contentType("application/json").content("{\"enabled\":true,\"hotDays\":90,\"batchSize\":100,\"intervalMs\":60000,\"previewDays\":365,\"revision\":0}"))
            .andExpect(status().isConflict());verify(repository,never()).claim(anyString(),anyLong(),anyBoolean());
    }
    @Test void noDeletionRouteExists() throws Exception {
        mvc.perform(post("/api/admin/edi/archive/cleanup").header("Authorization","Bearer test-token-with-at-least-24-characters"))
            .andExpect(status().isNotFound());
    }
}

package com.yt.ai.config;

import com.yt.ai.as2.AdminAccessFilter;
import com.yt.ai.infrastructure.adapter.port.StorageSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.env.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.nio.file.*;
import java.util.Map;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class EdiSettingsControllerTest {
    @TempDir Path temporary;
    @Test void settingsUseTheExistingManagementTokenAndJsonContract() throws Exception {
        Path root = temporary.toRealPath();
        var env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("commandLineArgs", Map.of("EDI_RUNTIME_CONFIG_FILE", root.resolve("config/settings.properties").toString())));
        var as2 = new As2Settings(); as2.setDataDir(Files.createDirectory(root.resolve("as2")).toString());
        var storage = new StorageSettings(); storage.setRoot(Files.createDirectory(root.resolve("edi")).toString());
        var service = new EdiSettingsService(as2, storage, new OrderWorkerSettings(), env);
        String token = "edi-settings-test-token-123456789";
        var mvc = MockMvcBuilders.standaloneSetup(new EdiSettingsController(service)).addFilters(new AdminAccessFilter(token)).build();
        mvc.perform(get("/api/admin/edi/settings")).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/edi/settings").header("Authorization", "Bearer " + token)).andExpect(status().isOk()).andExpect(jsonPath("$.code").value("0000")).andExpect(jsonPath("$.data.active.receiveConcurrency").value(8));
        mvc.perform(get("/api/admin/edi/settings").header("Authorization", "Bearer " + token).header("Origin", "https://other.example").header("Host", "edi.example")).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/edi/settings/storage-check").header("Authorization", "Bearer " + token).contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("400"));
    }
}

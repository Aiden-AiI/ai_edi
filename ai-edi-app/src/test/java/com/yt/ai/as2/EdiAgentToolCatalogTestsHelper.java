package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;

/** Test helper exposing package-private EdiAgentToolCatalog tool names. */
public final class EdiAgentToolCatalogTestsHelper {

    private EdiAgentToolCatalogTestsHelper() {}

    public static List<String> toolNames(ObjectMapper json) {
        return new EdiAgentToolCatalog(json).tools().stream().map(t -> t.name()).toList();
    }
}

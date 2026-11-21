package com.yt.ai.domain.genericworkflow;
import com.fasterxml.jackson.databind.JsonNode;
public interface ArtifactStore {
    JsonNode put(byte[] content,String mediaType);
    byte[] read(JsonNode reference);
}

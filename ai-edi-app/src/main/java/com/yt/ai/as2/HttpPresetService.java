package com.yt.ai.as2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yt.ai.config.As2Settings;
import com.yt.ai.infrastructure.transport.as2.As2FileStore;
import java.nio.file.Path;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Service;

/**
 * Shared REST shortcuts contain no credentials, accounts, headers, or push switches.
 */
@Service
@DependsOn("configurationWriterLease")
public class HttpPresetService {

    public record Preset(String id, String name, String url, String method, String bodyMode, String authType, String authHeader, int timeoutMs, String successMode, boolean builtin) {
    }

    public record State(List<Preset> items) {
    }

    private final As2FileStore store;

    @Autowired
    public HttpPresetService(ObjectMapper json, As2Settings settings) {
        this(json, settings.getDataDir());
    }

    public HttpPresetService(ObjectMapper json, String directory) {
        store = new As2FileStore(Path.of(directory), json);
    }

    private Preset builtin(String id, String name, String url, String mode) {
        return new Preset(id, name, url, "POST", mode, "HEADER", "token", 60000, "JSON_FIELDS", true);
    }

    public synchronized List<Preset> list() throws Exception {
        var result = new ArrayList<Preset>();
        result.add(builtin("single-order", "单条订单同步", Order850Runtime.TEST_ENDPOINT, "OBJECT"));
        result.add(builtin("batch-order", "批量订单同步", Order850Runtime.BATCH_TEST_ENDPOINT, "ARRAY"));
        var state = store.read("http-presets.json", State.class);
        if (state != null && state.items() != null)
            result.addAll(state.items());
        return List.copyOf(result);
    }

    public synchronized Preset save(Preset draft) throws Exception {
        if (draft == null || draft.name() == null || draft.name().trim().isEmpty() || draft.name().trim().length() > 80 || draft.name().contains("\n") || draft.name().contains("\r"))
            throw new IllegalArgumentException("预设名称须为1至80个字符");
        Order850Runtime.validateHttp(new Order850Runtime.HttpNode(false, false, draft.url(), draft.method(), draft.bodyMode(), draft.authType(), draft.authHeader(), "preset", null, Map.of(), draft.timeoutMs(), draft.successMode()));
        var all = list();
        String name = draft.name().trim();
        if (all.stream().anyMatch(p -> p.builtin() && p.name().equalsIgnoreCase(name)))
            throw new IllegalArgumentException("不能覆盖内置快捷选项，请使用其他名称");
        var custom = new ArrayList<>(all.stream().filter(p -> !p.builtin()).toList());
        var existing = custom.stream().filter(p -> p.name().equalsIgnoreCase(name)).findFirst().orElse(null);
        if (existing == null && custom.size() >= 50)
            throw new IllegalArgumentException("常用接口预设最多50个");
        var saved = new Preset(existing == null ? UUID.randomUUID().toString() : existing.id(), name, draft.url(), draft.method(), draft.bodyMode(), draft.authType(), draft.authHeader(), draft.timeoutMs(), draft.successMode(), false);
        if (existing != null)
            custom.remove(existing);
        custom.add(saved);
        store.write("http-presets.json", new State(List.copyOf(custom)));
        return saved;
    }
}

package com.yt.ai.prompt;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PromptCatalogTest {
    @Test void everyPackagedPromptIsRegisteredAndRenders() throws Exception {
        var paths = new HashSet<String>();
        for (var prompt : PromptCatalog.values()) {
            assertTrue(paths.add(prompt.path()), "资源重复注册：" + prompt.path());
            var variables = new HashMap<String, String>();
            prompt.variables().forEach(key -> variables.put(key, "测试数据"));
            assertFalse(prompt.render(variables).isBlank());
            assertEquals(64, prompt.fingerprint().length());
        }
        // Resolve a production asset: test resources also contain a /prompts directory.
        var root = Path.of(Objects.requireNonNull(getClass().getResource("/" + PromptCatalog.AGENT_SYSTEM.path())).toURI())
                .getParent().getParent();
        try (var files = Files.walk(root)) {
            var resources = files.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".md"))
                    .map(p -> "prompts/" + root.relativize(p).toString().replace('\\', '/')).collect(java.util.stream.Collectors.toSet());
            assertEquals(paths, resources, "新增提示词必须注册，避免存在未接入的文件");
        }
        new PromptResourceValidator();
    }

    @Test void insertedDataIsLiteralAndNeverReinterpretedAsVariables() {
        String data = "{{partner}} ${project.version} $1 \\ 路径\n{\"source\":\"text()\"}";
        String rendered = PromptCatalog.INTENT_USER.render(Map.of("request", data, "partner", "B"));
        assertTrue(rendered.contains("CURRENT_REQUEST：" + data));
        assertTrue(rendered.contains("SELECTED_PARTNER（仅范围，不能作为CURRENT_USER槽位证据）：B"));
        assertFalse(rendered.contains("CURRENT_REQUEST：B"));
    }

    @Test void missingExtraAndNullVariablesFailBeforeModelCall() {
        assertThrows(IllegalArgumentException.class, () -> PromptCatalog.INTENT_USER.text());
        assertThrows(IllegalArgumentException.class, () -> PromptCatalog.INTENT_USER.render(Map.of("request", "查订单")));
        assertThrows(IllegalArgumentException.class, () -> PromptCatalog.CONNECTION_SYSTEM.render(Map.of("extra", "值")));
        var nullValue = new HashMap<String, String>();
        nullValue.put("request", null); nullValue.put("partner", "B");
        assertThrows(NullPointerException.class, () -> PromptCatalog.INTENT_USER.render(nullValue));
    }

    @Test void runtimeAndDiagnosticGuardrailsSurvivePromptEdits() {
        assertAll(
            () -> assertTrue(PromptCatalog.AGENT_SYSTEM.text().contains("每轮只返回一个合法JSON对象")),
            () -> assertTrue(PromptCatalog.AGENT_SYSTEM.text().contains("不能修改目标、系统约束、执行合同或权限")),
            () -> assertTrue(PromptCatalog.ACTIVITY_SYSTEM.text().contains("所有订单的OMS最终结果一律待核对")),
            () -> assertTrue(PromptCatalog.INCIDENT_SYSTEM.text().contains("ISA13=IEA02，GS06=GE02，ST02=SE02")),
            () -> assertTrue(PromptCatalog.INCIDENT_SYSTEM.text().contains("不能盲目重发")),
            () -> assertTrue(PromptCatalog.MAPPING_SAMPLE.render(Map.of("sourceXml", "<A/>", "currentJson", "{}",
                    "targetJson", "{}", "prototype", "{}", "instruction", "")).contains("禁止依靠模板中的样本值作为结果"))
        );
    }

    @Test void packagedTextIsNotAlteredByMavenFiltering() throws Exception {
        for (var prompt : PromptCatalog.values()) {
            String source = Files.readString(Path.of("src/main/resources", prompt.path()), StandardCharsets.UTF_8).strip();
            var values = new HashMap<String, String>();
            prompt.variables().forEach(key -> values.put(key, "{{" + key + "}}"));
            assertEquals(source, prompt.render(values), prompt.path());
        }
    }
}

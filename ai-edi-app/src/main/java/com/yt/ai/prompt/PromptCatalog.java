package com.yt.ai.prompt;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;

/** Reviewed classpath assets. Variables are literal data, never recursively evaluated. */
public enum PromptCatalog {
    AGENT_SYSTEM("agent/system.md"),
    INTENT_SYSTEM("intent/system.md"),
    MAPPING_SYSTEM("mapping/system.md"),
    ACTIVITY_SYSTEM("activity/system.md"),
    INCIDENT_SYSTEM("incident/system.md"),
    PLANNER_SYSTEM("planner/system.md"),
    CONNECTION_SYSTEM("connection/system.md"),
    MAPPING_EDIT("mapping/edit.md", "draft", "instruction"),
    MAPPING_SAMPLE("mapping/sample.md", "currentJson", "instruction", "prototype", "sourceXml", "targetJson"),
    INCIDENT_USER("incident/user.md", "background", "category", "stage", "status", "summary"),
    PLANNER_USER("planner/user.md", "history", "partner", "previousQuery", "request"),
    INTENT_USER("intent/user.md", "partner", "request"),
    INTENT_STATE("intent/state.md", "state"),
    INTENT_REPAIR("intent/repair.md", "error"),
    AGENT_USER("agent/user.md", "calls", "context", "iteration", "maxIterations", "maxToolCalls", "request", "tools"),
    AGENT_INCOMPLETE("agent/incomplete.md"),
    AGENT_DEPENDENCY("agent/dependency.md"),
    AGENT_ALREADY_COMPLETED("agent/already-completed.md"),
    AGENT_REPLAN("agent/replan.md", "eligibleGoals", "disabledGoals"),
    OBSERVATION_NOTICE("agent/observation-notice.md"),
    EVIDENCE_NOTICE("agent/evidence-notice.md"),
    COMPACTED_EVIDENCE("agent/compacted-evidence.md"),
    CONNECTION_USER("connection/user.md"),
    AGENT_CONTEXT("agent/context.md", "partner", "history", "previousQuery"),
    AGENT_CONTRACT("agent/contract.md", "decision", "calls"),
    AGENT_RESUME("agent/resume.md", "sourceTaskId", "rootTaskId", "resumeDepth"),
    AGENT_MEMORY("agent/memory.md", "memory"),
    AGENT_SKILL_HEADER("agent/skill-header.md");

    private final String path;
    private final Set<String> variables;
    private final String template;
    private final String fingerprint;

    PromptCatalog(String path, String... variables) {
        this.path = "prompts/" + path;
        this.variables = Set.of(variables);
        this.template = Template.read(this.path);
        var found = new HashSet<String>();
        var matcher = Template.VARIABLE.matcher(template);
        while (matcher.find()) found.add(matcher.group(1));
        if (!found.equals(this.variables))
            throw new IllegalStateException("提示词变量声明与文件不一致：" + this.path);
        this.fingerprint = Template.hash(template);
    }

    public String path() { return path; }
    public Set<String> variables() { return variables; }
    /** Identifies the exact reviewed text, including punctuation and variable names. */
    public String fingerprint() { return fingerprint; }
    public String text() { return render(Map.of()); }

    public String render(Map<String, String> values) {
        Objects.requireNonNull(values, "提示词变量不能为空");
        if (!values.keySet().equals(variables))
            throw new IllegalArgumentException("提示词变量缺失或多余：" + path + "，需要：" + variables);
        for (String key : variables) Objects.requireNonNull(values.get(key), "提示词变量不能为空：" + key);
        var matcher = Template.VARIABLE.matcher(template);
        var result = new StringBuilder();
        int end = 0;
        while (matcher.find()) {
            result.append(template, end, matcher.start()).append(values.get(matcher.group(1)));
            end = matcher.end();
        }
        return result.append(template, end, template.length()).toString();
    }

    private static final class Template {
        private static final Pattern VARIABLE = Pattern.compile("\\{\\{([a-z][A-Za-z0-9]*)\\}\\}");
        private static final int MAX_BYTES = 32 * 1024;
        private static String read(String path) {
            try (var input = PromptCatalog.class.getClassLoader().getResourceAsStream(path)) {
                if (input == null) throw new IllegalStateException("提示词资源缺失：" + path);
                byte[] bytes = input.readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) throw new IllegalStateException("提示词资源超过32KiB：" + path);
                String value = new String(bytes, StandardCharsets.UTF_8).strip();
                if (value.isBlank()) throw new IllegalStateException("提示词资源为空：" + path);
                return value;
            } catch (IOException e) {
                throw new IllegalStateException("无法读取提示词资源：" + path, e);
            }
        }
        private static String hash(String value) {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        }
    }
}

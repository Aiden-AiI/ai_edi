package com.yt.ai.as2.intent;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Deterministic reading of AS2 configuration questions. It only answers when the subject is unambiguous;
 * every other phrasing is left to the model so a keyword can never widen or redirect the query.
 */
public final class ConfigQueryClassifier {
    public enum Subject { SELF, PARTNER }
    /** partnerCode is blank when the partner subject has neither an explicit mention nor a selected scope. */
    public record Query(Set<Subject> subjects, String partnerCode, boolean partnerExplicit, String evidence) {}

    private static final List<String> WRITES = List.of("新增", "新建", "创建", "添加", "修改", "更新", "改成", "改为", "设置为", "设为",
            "上传", "导入", "删除", "移除", "启用", "停用", "禁用", "轮换", "替换", "生成", "保存", "重推", "发送", "改");
    private static final List<String> EXPLAINS = List.of("如何", "怎么", "怎样", "为什么", "为何", "步骤", "教程", "原理", "区别", "什么是", "是什么意思");
    private static final List<String> OTHER_DOMAINS = List.of("工作流", "流程", "映射", "mapping", "mcp", "模型", "订单", "工具",
            "agent", "调度", "规则", "提示词", "日志", "数据库", "权限", "密码", "workflow", "856", "855", "850", "810", "846");
    private static final List<String> FIELDS = List.of("as2id", "as2标识", "as2身份", "as2配置", "as2参数", "as2信息", "证书", "公钥", "指纹",
            "url", "地址", "端点", "endpoint", "mdn", "签名算法", "加密算法", "压缩", "isa", "gsid");
    private static final List<String> SELF = List.of("我方", "本方", "我们", "我司", "本公司", "自己", "自身", "本地", "我的");
    private static final List<String> PARTNER = List.of("伙伴", "对方", "客户", "供应商", "partner", "对端");
    private static final Pattern PARTNER_OWNER = Pattern.compile("(我的|我们的|我方的|自己的)(交易|贸易)?(伙伴|客户|供应商|partner)");

    private ConfigQueryClassifier() {}

    /** knownPartners maps partner code to display name; only whole-token mentions are accepted. */
    public static Optional<Query> classify(String request, String selectedPartner, Map<String, String> knownPartners) {
        String original = Objects.toString(request, "").strip();
        if (original.matches("(?s).*(伙伴编码|伙伴名称|签名算法|加密算法|是否压缩|回执模式|是否签名)\\s*[:：].*"))
            return Optional.empty();
        String plain = original.replaceAll("[\\p{P}\\p{Z}\\s]", "").toLowerCase(Locale.ROOT);
        if (plain.isEmpty() || plain.length() > 80) return Optional.empty();
        if (containsAny(plain, WRITES) || containsAny(plain, EXPLAINS) || containsAny(plain, OTHER_DOMAINS)) return Optional.empty();

        String mentioned = mentionedPartner(original, knownPartners);
        // "我的伙伴" names a partner, not our own identity.
        String withoutOwner = PARTNER_OWNER.matcher(plain).replaceAll("伙伴");
        boolean self = containsAny(withoutOwner, SELF);
        boolean partner = mentioned != null || containsAny(withoutOwner, PARTNER);
        boolean field = containsAny(plain, FIELDS);
        boolean generic = plain.contains("配置") || plain.contains("参数") || plain.contains("身份");
        if ((!field && !generic) || (!self && !partner)) return Optional.empty();
        // A listing request about partners belongs to PARTNER_LIST, which the model distinguishes better.
        if (partner && !self && mentioned == null && !field && containsAny(plain, List.of("列出", "列表", "所有", "全部", "有哪些", "多少个", "几个")))
            return Optional.empty();

        var subjects = EnumSet.noneOf(Subject.class);
        if (self) subjects.add(Subject.SELF);
        if (partner) subjects.add(Subject.PARTNER);
        String code = mentioned != null ? mentioned : partner ? Objects.toString(selectedPartner, "").strip() : "";
        return Optional.of(new Query(subjects, code, mentioned != null, original));
    }

    static String mentionedPartner(String text, Map<String, String> known) {
        if (known == null) return null;
        String found = null;
        for (var entry : known.entrySet()) {
            boolean hit = token(text, entry.getKey(), 2) || token(text, entry.getValue(), 2);
            if (!hit) continue;
            if (found != null && !found.equals(entry.getKey())) return null;
            found = entry.getKey();
        }
        return found;
    }

    private static boolean token(String text, String value, int minLength) {
        if (value == null || value.isBlank() || value.strip().length() < minLength) return false;
        var pattern = Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(value.strip()) + "(?![A-Za-z0-9_])", Pattern.CASE_INSENSITIVE);
        return pattern.matcher(text).find();
    }

    private static boolean containsAny(String text, List<String> words) {
        for (String word : words) if (text.contains(word)) return true;
        return false;
    }
}

package com.yt.ai.domain.ops.service;

import com.yt.ai.domain.ops.model.P2AiModels.SkuMapping;
import com.yt.ai.domain.ops.model.P2AiModels.SkuSuggestion;
import java.util.*;

/** P2-3 SKU / UPC 确定性相似度推荐策略。 */
public final class SkuMatchingPolicy {

    private SkuMatchingPolicy() {}

    public static List<SkuSuggestion> suggestTopMatches(
            String externalSku, String upc, String itemName, List<SkuMapping> catalog, int topN) {
        if (catalog == null || catalog.isEmpty()) {
            return List.of();
        }
        String normExt = normalizeCode(externalSku);
        String normUpc = normalizeCode(upc);
        Set<String> queryTokens = tokenize(itemName);
        int limit = topN <= 0 ? 3 : Math.min(topN, 10);

        List<SkuSuggestion> scored = new ArrayList<>();
        Set<String> seenInternal = new HashSet<>();
        for (SkuMapping entry : catalog) {
            if (entry.internalSku() == null || entry.internalSku().isBlank()) {
                continue;
            }
            double score = 0.0;
            String reason = "";
            String entryUpc = normalizeCode(entry.upc());
            String entryExt = normalizeCode(entry.externalSku());
            String entryInt = normalizeCode(entry.internalSku());

            if (!normUpc.isEmpty() && normUpc.equals(entryUpc)) {
                score = 0.98;
                reason = "UPC 条码精确一致";
            } else if (!normExt.isEmpty() && (normExt.equals(entryExt) || normExt.equals(entryInt))) {
                score = 0.95;
                reason = "SKU 编码高度一致";
            } else {
                double codeSim = Math.max(codeSimilarity(normExt, entryExt), codeSimilarity(normExt, entryInt));
                double nameSim = jaccard(queryTokens, tokenize(entry.itemName()));
                score = Math.max(codeSim * 0.9, nameSim * 0.85);
                if (codeSim >= nameSim && codeSim > 0) {
                    reason = "编码字符相似度匹配";
                } else if (nameSim > 0) {
                    reason = "商品描述关键词相似";
                }
            }
            if (score >= 0.30 && seenInternal.add(entry.internalSku())) {
                scored.add(new SkuSuggestion(
                        entry.externalSku(),
                        entry.upc(),
                        entry.internalSku(),
                        entry.itemName(),
                        Math.round(score * 100.0) / 100.0,
                        reason));
            }
        }
        scored.sort(Comparator.comparingDouble(SkuSuggestion::confidence).reversed()
                .thenComparing(SkuSuggestion::internalSku));
        return scored.size() > limit ? List.copyOf(scored.subList(0, limit)) : List.copyOf(scored);
    }

    private static String normalizeCode(String s) {
        return Objects.toString(s, "").replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.ROOT);
    }

    private static Set<String> tokenize(String s) {
        String clean = Objects.toString(s, "").toLowerCase(Locale.ROOT).trim();
        if (clean.isEmpty()) return Set.of();
        var set = new LinkedHashSet<String>();
        for (String tok : clean.split("[^a-z0-9\\u4e00-\\u9fa5]+")) {
            if (!tok.isBlank()) set.add(tok);
        }
        return set;
    }

    private static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0.0;
        int inter = 0;
        for (String s : a) if (b.contains(s)) inter++;
        int union = a.size() + b.size() - inter;
        return union == 0 ? 0.0 : (double) inter / union;
    }

    private static double codeSimilarity(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return 0.0;
        if (a.equals(b)) return 1.0;
        int dist = levenshtein(a, b);
        int maxLen = Math.max(a.length(), b.length());
        return Math.max(0.0, 1.0 - (double) dist / maxLen);
    }

    private static int levenshtein(String a, String b) {
        int[] dp = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) dp[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int prev = dp[0];
            dp[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int tmp = dp[j];
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                dp[j] = Math.min(Math.min(dp[j] + 1, dp[j - 1] + 1), prev + cost);
                prev = tmp;
            }
        }
        return dp[b.length()];
    }
}

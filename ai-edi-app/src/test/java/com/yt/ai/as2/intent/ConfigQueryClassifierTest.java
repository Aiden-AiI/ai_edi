package com.yt.ai.as2.intent;

import static com.yt.ai.as2.intent.ConfigQueryClassifier.Subject.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class ConfigQueryClassifierTest {
    static final Map<String, String> PARTNERS = Map.of("UI_TEST", "yt", "ACME", "艾克米");

    Optional<ConfigQueryClassifier.Query> classify(String text) {
        return ConfigQueryClassifier.classify(text, "UI_TEST", PARTNERS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"我想查自己的配置", "我的配置是什么", "我方AS2 ID是多少", "本方接收URL和公钥证书",
            "我方证书什么时候过期", "查一下我们的AS2配置", "我想查自己的配置，例如as2 id、接收url、公钥证书"})
    void ownIdentityQuestionsTargetOnlySelf(String text) {
        var query = classify(text).orElseThrow(() -> new AssertionError(text));
        assertEquals(EnumSet.of(SELF), query.subjects(), text);
    }

    @Test
    void myPartnerMeansSelectedPartnerNotOwnIdentity() {
        var query = classify("可以查到我的交易伙伴配置吗").orElseThrow();
        assertEquals(EnumSet.of(PARTNER), query.subjects());
        assertEquals("UI_TEST", query.partnerCode());
        assertFalse(query.partnerExplicit());
    }

    @Test
    void explicitPartnerOverridesSelectedScope() {
        var query = classify("ACME的接收url是什么").orElseThrow();
        assertEquals(EnumSet.of(PARTNER), query.subjects());
        assertEquals("ACME", query.partnerCode());
        assertTrue(query.partnerExplicit());
        assertEquals("ACME", classify("查一下艾克米的证书").orElseThrow().partnerCode());
    }

    @Test
    void bothSubjectsProduceTwoTargets() {
        var query = classify("我方和对方的AS2 ID分别是什么").orElseThrow();
        assertEquals(EnumSet.of(SELF, PARTNER), query.subjects());
        assertEquals("UI_TEST", query.partnerCode());
    }

    @Test
    void partnerWithoutScopeIsLeftBlankForClarification() {
        var query = ConfigQueryClassifier.classify("伙伴的签名算法是什么", "", PARTNERS).orElseThrow();
        assertEquals("", query.partnerCode());
    }

    @Test
    void partnerCodeMustBeAWholeToken() {
        assertNull(ConfigQueryClassifier.mentionedPartner("ACMEX的证书", PARTNERS));
        assertEquals("ACME", ConfigQueryClassifier.mentionedPartner("看下 acme 证书", PARTNERS));
    }

    @ParameterizedTest
    @ValueSource(strings = {"我的工作流配置", "查看我的MCP配置", "我的模型配置是什么", "修改我方证书", "上传我方公钥证书",
            "如何配置我方证书", "AS2 ID是什么意思", "接收url是什么", "查看配置", "列出所有伙伴", "我的伙伴有哪些",
            "我方AS2 ID改成ABC", "最近一小时订单", "你好",
            "伙伴编码： YT_TEST_2\n伙伴名称：知行之桥测试环境\n签名算法：SHA-256"})
    void otherPhrasingsAreLeftToTheModel(String text) {
        assertTrue(classify(text).isEmpty(), text);
    }
}

package com.yt.ai.auth;

/** 统一身份登录端口；便于测试替换，也避免控制器直接依赖 HTTP 细节。 */
public interface OaIdentityProvider {

    OaAuthClient.Identity signIn(String account, String password);

    default String dingTalkClientId() { throw new UnsupportedOperationException(); }

    default OaAuthClient.Identity signInWithDingTalk(String authCode) { throw new UnsupportedOperationException(); }
}

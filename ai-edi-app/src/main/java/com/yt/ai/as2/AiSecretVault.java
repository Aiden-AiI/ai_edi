package com.yt.ai.as2;
import com.yt.ai.config.As2Settings;
import com.yt.ai.infrastructure.security.CredentialCipher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
@Service
public class AiSecretVault {
 private final String password;
 private final CredentialCipher credentialCipher;
 @Autowired
 public AiSecretVault(As2Settings settings){this(settings.effectiveCredentialKey(),settings.effectiveCredentialPreviousKey());}
 public AiSecretVault(String password){this(password,"");}
 public AiSecretVault(String password,String previousPassword){this.password=password==null?"":password;this.credentialCipher=new CredentialCipher("edi-connectors",this.password,previousPassword);}
 public String seal(String value){
  if(password.length()<16)throw new IllegalStateException("保存凭据需要配置至少16位主密钥（EDI_CREDENTIAL_MASTER_KEY 或 EDI_AS2_KEYSTORE_PASSWORD）");
  try{return credentialCipher.encrypt(value);}catch(Exception e){throw new IllegalStateException("凭据加密失败");}
 }
 public String open(String value){
  if(password.length()<16)throw new IllegalStateException("解密凭据需要配置至少16位主密钥（EDI_CREDENTIAL_MASTER_KEY 或 EDI_AS2_KEYSTORE_PASSWORD）");
  try{return credentialCipher.decrypt(value);}
  catch(Exception e){throw new IllegalStateException("凭据无法解密，请核对密钥或重新配置");}
 }
 /** 若存量密文仍为历史 v1 格式或旧密钥加密，在保存时自动重加密升级至当前 v2 主密钥。 */
 public String reencryptIfNeeded(String stored){
  if(stored==null||stored.isBlank()||password.length()<16||!credentialCipher.needsReencrypt(stored))return stored;
  return seal(open(stored));
 }
}

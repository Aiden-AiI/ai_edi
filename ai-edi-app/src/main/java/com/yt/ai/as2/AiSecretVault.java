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
 public AiSecretVault(As2Settings settings){this(settings.getKeystorePassword());}
 public AiSecretVault(String password){this.password=password;this.credentialCipher=new CredentialCipher("edi-connectors",password);}
 public String seal(String value){
  if(password.length()<16)throw new IllegalStateException("保存凭据需要配置至少16位EDI_AS2_KEYSTORE_PASSWORD");
  try{return credentialCipher.encrypt(value);}catch(Exception e){throw new IllegalStateException("凭据加密失败");}
 }
 public String open(String value){
  try{String[] parts=value.split(":",2);return credentialCipher.decrypt(parts[0],parts[1]);}
  catch(Exception e){throw new IllegalStateException("凭据无法解密，请核对密钥或重新配置");}
 }
}

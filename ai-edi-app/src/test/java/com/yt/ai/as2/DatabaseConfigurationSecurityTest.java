package com.yt.ai.as2;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import org.springframework.core.env.StandardEnvironment;
import static org.junit.jupiter.api.Assertions.*;
class DatabaseConfigurationSecurityTest {
 @Test void devDatabasePasswordRequiresExplicitInjection() throws Exception {
  String text=Files.readString(Path.of("src/main/resources/application-dev.yml"));
  String line=text.lines().filter(l->l.stripLeading().startsWith("password:")).findFirst().orElseThrow();
  assertTrue(line.strip().equals("password: ${SPRING_DATASOURCE_PASSWORD}"),"Database password must be injected; actual value deliberately omitted");
 }
 @Test void composeDatabasePasswordsRequireExplicitInjection() throws Exception {
  String text=Files.readString(Path.of("../docs/dev-ops/docker-compose-environment.yml"));
  var lines=text.lines().filter(l->l.stripLeading().startsWith("MYSQL_ROOT_PASSWORD:") || l.stripLeading().startsWith("- MYSQL_ROOT_PASSWORD=")).toList();
  assertEquals(2,lines.size(),"Both Compose credential declarations must remain covered");
  for(String line:lines) assertTrue(line.contains("${MYSQL_ROOT_PASSWORD:?"),"Compose database credentials must be injected; values omitted");
 }
 @Test void productionProfileDisablesRuntimeDdlAndKeepsSchemaGuardOn() throws Exception {
  String text=Files.readString(Path.of("src/main/resources/application-prod.yml"));
  assertTrue(text.contains("schema-init-enabled: ${EDI_ORDER850_SCHEMA_INIT_ENABLED:false}"),"prod must default schema-init off");
  assertTrue(text.contains("schema-guard-enabled: ${EDI_ORDER850_SCHEMA_GUARD_ENABLED:true}"),"prod must default schema-guard on");
 }
 @Test void missingSecretHasNoRealCredentialFallback() {
  var env=new StandardEnvironment();env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
  assertThrows(IllegalArgumentException.class,()->env.resolveRequiredPlaceholders("${SPRING_DATASOURCE_PASSWORD}"));
 }
}

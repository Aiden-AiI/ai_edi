package com.yt.ai.as2;
import com.yt.ai.domain.translation.service.X12TestMessageGenerator;
import com.yt.ai.infrastructure.dao.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;

class OutboundEnvironmentMigrationTest {
    @Test void existingFrozenRowsBackfillWithoutPayloadChangesAndRollbackDetectsCollisions() throws Exception {
        for (String type : List.of("855","856")) {
            String business=type.equals("855")?"order_id":"asn_number", table="edi_order"+type+"_job";
            var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
            var db=new JdbcTemplate(ds);
            String schema=new String(getClass().getResourceAsStream("/db/order"+type+".sql").readAllBytes(),StandardCharsets.UTF_8);
            schema=schema.replace("environment CHAR(1) GENERATED ALWAYS AS (SUBSTRING(x12_body,103,1)),","")
                .replace("CONSTRAINT uq_order"+type+"_environment UNIQUE (partner_code, environment, "+business+")","CONSTRAINT legacy_identity UNIQUE (partner_code, "+business+")");
            for(String sql:schema.split(";")) if(!sql.isBlank()) db.execute(sql);
            var helper=new Order850RuntimeTest();
            String frozen=X12TestMessageGenerator.generate(helper.partner(),X12TestMessageGenerator.Direction.OUTBOUND).content();
            frozen=frozen.substring(0,102)+"T"+frozen.substring(103);
            String insert="INSERT INTO "+table+"(id,partner_code,"+business+",purchase_order,payload_hash,json_body,x12_body,status,detail,created_at,updated_at"+(type.equals("856")?",mapping_profile":"")+") VALUES(?,?,?,?,?,?,?,?,?,?,?"+(type.equals("856")?",''":"")+")";
            db.update(insert,"old","TEST","BUSINESS","PO","h","{}",frozen,"READY","old",1,1);
            assertThrows(IllegalStateException.class,()->mapper(type,ds,false),"Legacy key must not silently remain active");
            assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE SUBSTRING(x12_body,103,1) NOT IN ('T','P')",Integer.class));
            db.execute("ALTER TABLE "+table+" ADD COLUMN environment CHAR(1) GENERATED ALWAYS AS (SUBSTRING(x12_body,103,1))");
            assertEquals("T",db.queryForObject("SELECT environment FROM "+table+" WHERE id='old'",String.class));
            assertEquals(frozen,db.queryForObject("SELECT x12_body FROM "+table+" WHERE id='old'",String.class));
            db.execute("ALTER TABLE "+table+" DROP CONSTRAINT legacy_identity");
            db.execute("ALTER TABLE "+table+" ADD CONSTRAINT uq_order"+type+"_environment UNIQUE(partner_code,environment,"+business+")");
            mapper(type,ds,false);mapper(type,ds,false); // repeat startup reads metadata without DDL
            String production=frozen.substring(0,102)+"P"+frozen.substring(103);
            db.update(insert,"new","TEST","BUSINESS","PO","h","{}",production,"READY","new",2,2);
            assertThrows(DuplicateKeyException.class,()->db.update(insert,"dup","TEST","BUSINESS","PO","h","{}",production,"READY","duplicate",3,3));
            assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM "+table,Integer.class));
            // A rollback to the legacy key is unsafe after cross-environment IDs coexist; precheck must refuse it.
            assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM (SELECT partner_code,"+business+" FROM "+table+" GROUP BY partner_code,"+business+" HAVING COUNT(*)>1) collisions",Integer.class));
            assertEquals(frozen,db.queryForObject("SELECT x12_body FROM "+table+" WHERE id='old'",String.class));
        }
    }
    private void mapper(String type,DataSource source,boolean init) {
        if(type.equals("855")) new Order855Mapper(source,init); else new Order856Mapper(source,init);
    }
}

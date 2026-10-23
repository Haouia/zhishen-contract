package cn.zhishen.contracts;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static cn.zhishen.contracts.Values.*;

@Component
public class PilotInitializer implements SmartInitializingSingleton {
    private final Db db;private final PilotSettings pilot;private final String username;private final String password;private final TransactionTemplate tx;
    public PilotInitializer(Db db,PilotSettings pilot,
                            @Value("${app.pilot.admin-username:}") String username,
                            @Value("${app.pilot.admin-password:}") String password,
                            PlatformTransactionManager manager) {
        this.db=db;this.pilot=pilot;this.username=username;this.password=password;this.tx=new TransactionTemplate(manager);
    }
    @Override public void afterSingletonsInstantiated() {tx.executeWithoutResult(status->initialize());}
    private void initialize() {
        var marker=db.one("SELECT * FROM pilot_instance WHERE id=1 FOR UPDATE");
        if(!pilot.enabled()) {
            if(marker!=null)throw new IllegalStateException("Pilot database cannot start with APP_PILOT_ENABLED=false");
            return;
        }
        if(marker==null) {
            if(db.count("SELECT COUNT(*) FROM users")!=0 || db.count("SELECT COUNT(*) FROM contracts")!=0)
                throw new IllegalStateException("Pilot mode requires a new empty database");
            db.update("INSERT INTO pilot_instance(id,client_id,instance_id) VALUES(1,?,?)",pilot.configuredClientId(),java.util.UUID.randomUUID().toString());
        } else if(!pilot.configuredClientId().equals(marker.get("client_id"))) {
            throw new IllegalStateException("APP_PILOT_CLIENT_ID differs from the database marker");
        }
        String recoveryState=marker==null?"ready":String.valueOf(marker.get("recovery_state"));
        if(!java.util.Set.of("ready","reconciled").contains(recoveryState))
            throw new IllegalStateException("Restored pilot database requires security reconciliation before startup");
        if(db.count("SELECT COUNT(*) FROM pilot_instance WHERE id=1 AND model_recovery_counters_ready=0")!=0)
            throw new IllegalStateException("Model recovery identifier counters must be finalized before startup");
        if(marker!=null) {
            Object instance=marker.get("instance_id");
            if(instance==null&&"ready".equals(recoveryState))
                db.update("UPDATE pilot_instance SET instance_id=? WHERE id=1 AND instance_id IS NULL",java.util.UUID.randomUUID().toString());
            else {
                try {java.util.UUID.fromString(String.valueOf(instance));}
                catch(IllegalArgumentException error) {throw new IllegalStateException("Pilot recovery instance identifier is invalid");}
            }
        }
        if(db.count("SELECT COUNT(*) FROM contracts WHERE client_id<>?",pilot.configuredClientId())!=0)
            throw new IllegalStateException("Database contains contracts from another client");
        if(db.count("SELECT COUNT(*) FROM contracts WHERE client_id=? AND (source_channel IS NULL OR authorization_reference IS NULL OR authorization_reference='' OR retention_until IS NULL)",pilot.configuredClientId())!=0)
            throw new IllegalStateException("Pilot contracts lack source, authorization or retention metadata; verify and repair before startup");
        if(db.count("SELECT COUNT(*) FROM contracts WHERE client_id=? AND category<>?",pilot.configuredClientId(),pilot.contractCategory())!=0)
            throw new IllegalStateException("Pilot database contains contracts outside the configured category");
        if("reconciled".equals(recoveryState)) {
            Object reference=marker.get("recovery_reference");
            if(!(reference instanceof String ref)||!ref.matches("[A-Za-z0-9][A-Za-z0-9_-]{5,79}")||marker.get("reconciled_at")==null
                    ||db.count("SELECT COUNT(*) FROM users WHERE active=1")!=0
                    ||db.count("SELECT COUNT(*) FROM users WHERE credential_reset_required=0")!=0
                    ||db.count("SELECT COUNT(*) FROM sessions")!=0
                    ||db.count("SELECT COUNT(*) FROM contract_members WHERE active=1")!=0
                    ||db.count("SELECT COUNT(*) FROM tasks WHERE status='pending'")!=0
                    ||db.count("SELECT COUNT(*) FROM user_invitations WHERE consumed_at IS NULL AND revoked_at IS NULL")!=0)
                throw new IllegalStateException("Recovery security state is incomplete; accounts, sessions, grants and pending tasks must be quarantined");
            long administrator=createAdministrator();
            db.update("UPDATE pilot_instance SET recovery_state='ready' WHERE id=1");
            db.audit(administrator,"恢复核对后建立新管理员",ref);
        } else if(db.count("SELECT COUNT(*) FROM users")==0) {
            createAdministrator();
        }
    }
    private long createAdministrator() {
        if(username==null || !username.matches("[a-zA-Z0-9_-]{3,40}"))
            throw new IllegalArgumentException("APP_PILOT_ADMIN_USERNAME is required for a new pilot administrator");
        strongPassword(password);
        if(db.one("SELECT id FROM users WHERE username=? FOR UPDATE",username)!=null)
            throw new IllegalStateException("Recovery requires a new administrator username; restored credentials cannot be reused");
        return db.insert("INSERT INTO users(username,name,password,role,created_at) VALUES(?,?,?,'admin',?)",
                username,"管理员",Values.password(password),Db.now());
    }
}

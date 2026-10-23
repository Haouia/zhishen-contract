package cn.zhishen.contracts;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PilotInitializerTest {
    @Test void rejectsStartupBeforeRecoveredIdentifierCountersAreFinalized(){
        var db=mock(Db.class);
        when(db.one("SELECT * FROM pilot_instance WHERE id=1 FOR UPDATE")).thenReturn(Map.of("client_id","client-a","recovery_state","reconciled","instance_id",java.util.UUID.randomUUID().toString()));
        when(db.count("SELECT COUNT(*) FROM pilot_instance WHERE id=1 AND model_recovery_counters_ready=0")).thenReturn(1L);
        assertTrue(assertThrows(IllegalStateException.class,initializer(db)::afterSingletonsInstantiated).getMessage().contains("identifier counters"));
    }
    private PilotInitializer initializer(Db db) {
        var model=new ModelSettings("mock",null,null,null,false,false,null,null,0,0);
        var pilot=new PilotSettings(true,"client-a",false,model,"技术服务",90,false);
        var manager=mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return new PilotInitializer(db,pilot,"pilot_admin","PilotTest2026!!",manager);
    }
    @Test void rejectsExistingPilotContractsWithoutProvenance() {
        var db=mock(Db.class);
        when(db.one("SELECT * FROM pilot_instance WHERE id=1 FOR UPDATE"))
                .thenReturn(Map.of("client_id","client-a","recovery_state","ready"));
        when(db.count("SELECT COUNT(*) FROM users")).thenReturn(1L);
        when(db.count("SELECT COUNT(*) FROM contracts WHERE client_id=? AND (source_channel IS NULL OR authorization_reference IS NULL OR authorization_reference='' OR retention_until IS NULL)","client-a"))
                .thenReturn(1L);
        assertTrue(assertThrows(IllegalStateException.class,initializer(db)::afterSingletonsInstantiated).getMessage().contains("lack source"));
    }
    @Test void unreconciledBackupCannotStart() {
        var db=mock(Db.class);
        when(db.one("SELECT * FROM pilot_instance WHERE id=1 FOR UPDATE"))
                .thenReturn(Map.of("client_id","client-a","recovery_state","required"));
        when(db.count("SELECT COUNT(*) FROM users")).thenReturn(1L);
        assertThrows(IllegalStateException.class,initializer(db)::afterSingletonsInstantiated);
    }
    @ParameterizedTest
    @ValueSource(strings={"SELECT COUNT(*) FROM users WHERE active=1","SELECT COUNT(*) FROM users WHERE credential_reset_required=0","SELECT COUNT(*) FROM sessions",
            "SELECT COUNT(*) FROM contract_members WHERE active=1","SELECT COUNT(*) FROM tasks WHERE status='pending'",
            "SELECT COUNT(*) FROM user_invitations WHERE consumed_at IS NULL AND revoked_at IS NULL"})
    void reconciledBackupWithRemainingSecurityStateCannotStart(String query) {
        var db=mock(Db.class);
        when(db.one("SELECT * FROM pilot_instance WHERE id=1 FOR UPDATE"))
                .thenReturn(Map.of("client_id","client-a","instance_id","11111111-1111-4111-8111-111111111111","recovery_state","reconciled","recovery_reference","DEMO-RECOVERY-001","reconciled_at","2026-10-19T00:00:00Z"));
        when(db.count("SELECT COUNT(*) FROM users")).thenReturn(1L);
        when(db.count(query)).thenReturn(1L);
        assertTrue(assertThrows(IllegalStateException.class,initializer(db)::afterSingletonsInstantiated)
                .getMessage().contains("Recovery security state is incomplete"));
    }
}

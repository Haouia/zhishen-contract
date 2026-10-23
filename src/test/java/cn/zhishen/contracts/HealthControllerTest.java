package cn.zhishen.contracts;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HealthControllerTest {
    private final Db db=mock(Db.class);
    private final PilotSettings pilot=mock(PilotSettings.class);
    private final HealthController controller=new HealthController(db,pilot);

    @Test void livenessDoesNotDependOnDatabase() {
        assertEquals("UP",controller.live().get("status"));
        verifyNoInteractions(db,pilot);
    }
    @Test void readinessChecksDatabase() {
        when(db.count("SELECT 1")).thenReturn(1L);
        assertEquals(200,controller.ready().getStatusCode().value());
    }
    @Test void databaseFailureReturnsOnlySafeStatus() {
        when(db.count("SELECT 1")).thenThrow(new DataAccessResourceFailureException("private database password and URL"));
        var response=controller.ready();
        assertEquals(503,response.getStatusCode().value());
        assertEquals(java.util.Map.of("status","DOWN"),response.getBody());
    }
    @Test void quarantinedOrWrongPilotCannotBeReady() {
        when(db.count("SELECT 1")).thenReturn(1L);
        when(pilot.enabled()).thenReturn(true);
        when(pilot.configuredClientId()).thenReturn("client-a");
        assertEquals(503,controller.ready().getStatusCode().value());
    }
    @Test void approvedPilotMarkerIsRequired() {
        when(db.count("SELECT 1")).thenReturn(1L);
        when(pilot.enabled()).thenReturn(true);
        when(pilot.configuredClientId()).thenReturn("client-a");
        when(db.count("SELECT COUNT(*) FROM pilot_instance WHERE id=1 AND client_id=? AND recovery_state='ready'","client-a")).thenReturn(1L);
        assertEquals(java.util.Map.of("status","UP"),controller.ready().getBody());
    }
}

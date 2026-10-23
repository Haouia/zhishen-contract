package cn.zhishen.contracts;

import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/health")
public class HealthController {
    private final Db db;private final PilotSettings pilot;
    public HealthController(Db db,PilotSettings pilot) {this.db=db;this.pilot=pilot;}
    @GetMapping("/live") public Map<String,String> live() {return Map.of("status","UP");}
    @GetMapping("/ready") public ResponseEntity<Map<String,String>> ready() {
        try {
            if(db.count("SELECT 1")==1 && (!pilot.enabled()
                    ||db.count("SELECT COUNT(*) FROM pilot_instance WHERE id=1 AND client_id=? AND recovery_state='ready'",pilot.configuredClientId())==1))
                return ResponseEntity.ok(Map.of("status","UP"));
        } catch(DataAccessException ignored) {}
        return ResponseEntity.status(503).body(Map.of("status","DOWN"));
    }
}

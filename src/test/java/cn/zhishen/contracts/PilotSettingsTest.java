package cn.zhishen.contracts;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class PilotSettingsTest {
    private final ModelSettings mock=new ModelSettings("mock",null,null,null,false,false,null,null,0,0);

    @Test void pilotRequiresAnIsolatedClientAndNoDemoOrExternalReview() {
        assertThrows(IllegalArgumentException.class,()->new PilotSettings(true,"",false,mock,"技术服务",90,false));
        assertThrows(IllegalArgumentException.class,()->new PilotSettings(true,"Client A",false,mock,"技术服务",90,false));
        assertThrows(IllegalArgumentException.class,()->new PilotSettings(true,"client-a",true,mock,"技术服务",90,false));
        var external=new ModelSettings("http",null,null,null,true,false,null,null,0,0);
        assertThrows(IllegalArgumentException.class,()->new PilotSettings(true,"client-a",false,external,"技术服务",90,false));
    }

    @Test void pilotRejectsMissingOrOtherClientAndLegacyModeRemainsCompatible() {
        var pilot=new PilotSettings(true,"client-a",false,mock,"技术服务",90,false);
        assertEquals("client-a",pilot.clientId(Map.of("client_id","client-a")));
        assertThrows(ApiException.class,()->pilot.clientId(Map.of()));
        assertThrows(ApiException.class,()->pilot.clientId(Map.of("client_id","client-b")));
        assertThrows(ApiException.class,()->pilot.requireContract(Map.of("client_id","client-b")));
        assertDoesNotThrow(()->pilot.requireContract(Map.of("client_id","client-a")));
        assertEquals("",new PilotSettings(false,"",true,mock,"技术服务",90,false).clientId(Map.of()));
    }

    @Test void pilotAcceptsOnlyApprovedTypeAndExternalAuthorizationReference() {
        var pilot=new PilotSettings(true,"client-a",false,mock,"技术服务",90,false);
        assertEquals("技术服务",pilot.category(Map.of("category","技术服务")));
        assertThrows(ApiException.class,()->pilot.category(Map.of("category","其他")));
        assertEquals("DEMO-AUTH-001",pilot.authorizationReference(Map.of("authorization_reference","DEMO-AUTH-001")));
        assertThrows(ApiException.class,()->pilot.authorizationReference(Map.of("authorization_reference","真实合同正文")));
        assertNotNull(pilot.retentionUntil());
    }
}

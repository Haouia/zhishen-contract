package cn.zhishen.contracts;

import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InvitationServiceTest {
    private final Db db=mock(Db.class);
    private final PilotSettings pilot=mock(PilotSettings.class);
    private final InvitationService service=new InvitationService(db,pilot);
    private final Map<String,Object> admin=Map.of("id",1L,"role","admin");
    private final String token="a".repeat(43);
    @BeforeEach void setup() {when(pilot.enabled()).thenReturn(true);when(db.one(anyString(),any(Object[].class))).thenReturn(null);}
    @Test void onlyPilotAdministratorsMayInvite() {
        assertEquals(403,assertThrows(ApiException.class,()->service.create(Map.of("id",2L,"role","member"),Map.of())).status);
        when(pilot.enabled()).thenReturn(false);
        assertEquals(403,assertThrows(ApiException.class,()->service.create(admin,Map.of())).status);
        verifyNoInteractions(db);
    }
    @Test void administratorCannotChooseTheInitialPassword() {
        assertEquals(400,assertThrows(ApiException.class,()->service.create(admin,Map.of("password","Administrator2026!!"))).status);
        verifyNoInteractions(db);
    }
    @Test void malformedTokensFailWithoutDatabaseOrHashWork() {
        var error=assertThrows(ApiException.class,()->service.accept(Map.of("token","bad","new_password","Personal2026!!")));
        assertEquals("INVITATION_INVALID",error.code);verifyNoInteractions(db);
    }
    @Test void weakPasswordDoesNotConsumeTheInvitation() {
        assertEquals(400,assertThrows(ApiException.class,()->service.accept(Map.of("token",token,"new_password","short"))).status);
        verifyNoInteractions(db);
    }
    @Test void unknownTokenHasTheSamePublicError() {
        assertEquals("INVITATION_INVALID",assertThrows(ApiException.class,()->service.accept(Map.of("token",token,"new_password","Personal2026!!"))).code);
    }
    @Test void duplicateUsernameDoesNotIssueASecret() {
        when(db.count("SELECT COUNT(*) FROM users WHERE username=?","invited_member")).thenReturn(1L);
        assertEquals(409,assertThrows(ApiException.class,()->service.create(admin,Map.of("username","invited_member","name","虚构成员","role","member"))).status);
        verify(db,never()).insert(anyString(),any(Object[].class));
    }
    @Test void issuedSecretIsOnlyReturnedOnceAndStoredAsADigest() {
        when(db.insert(anyString(),any(Object[].class))).thenReturn(8L);
        var result=service.create(admin,Map.of("username","invited_member","name","虚构成员","role","member"));
        String secret=(String)result.get("invitation_token");assertTrue(secret.matches("[A-Za-z0-9_-]{43}"));
        assertEquals(8L,result.get("id"));assertEquals(86400,result.get("expires_in_seconds"));
        var writes=mockingDetails(db).getInvocations().stream().filter(call->Set.of("insert","update","audit").contains(call.getMethod().getName())).toList();
        assertFalse(writes.stream().anyMatch(call->Arrays.asList(call.getArguments()).contains(secret)));
        assertTrue(writes.stream().anyMatch(call->Arrays.asList(call.getArguments()).contains(Values.sha(secret))));
    }
}

package cn.zhishen.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PilotDeletionJournalTest {
    @TempDir Path directory;
    final ObjectMapper mapper=new ObjectMapper();
    final Db db=mock(Db.class);
    final String instance=UUID.randomUUID().toString(),contract=UUID.randomUUID().toString();
    PilotDeletionJournal journal(){return new PilotDeletionJournal(db,new PilotSettings(true,"client-a",false,
            new ModelSettings("mock",null,null,null,false,false,null,null,0,0),"技术服务",90,false),mapper,directory.resolve("deletions.jsonl").toString());}
    Map<String,Object> marker(long sequence,String hash){return Map.of("client_id","client-a","instance_id",instance,
            "recovery_state","ready","deletion_sequence",sequence,"deletion_sha256",hash);}
    LinkedHashMap<String,Object> entry(){
        var value=new LinkedHashMap<String,Object>();value.put("format",PilotDeletionJournal.FORMAT);value.put("client_id","client-a");
        value.put("instance_id",instance);value.put("sequence",1);value.put("previous_sha256",PilotDeletionJournal.ZERO);
        value.put("contract_recovery_id",contract);value.put("recorded_at",Instant.now().toString());value.put("reason","manual");return value;
    }
    byte[] line(Map<String,Object> value)throws Exception{return (mapper.writeValueAsString(value)+"\n").getBytes(StandardCharsets.UTF_8);}
    void source(long sequence,String hash){when(db.one("SELECT client_id,instance_id,recovery_state,deletion_sequence,deletion_sha256 FROM pilot_instance WHERE id=1 FOR UPDATE")).thenReturn(marker(sequence,hash));}
    @Test void durableRecordPrecedesDatabaseHeadAndUsesStableContractIdentity()throws Exception {
        source(0,PilotDeletionJournal.ZERO);Path file=directory.resolve("deletions.jsonl");
        doAnswer(call->{assertTrue(Files.size(file)>0);return 1;})
                .when(db).update(eq("UPDATE pilot_instance SET deletion_sequence=?,deletion_sha256=? WHERE id=1"),eq(1L),anyString());
        journal().record(contract,"manual");assertTrue(Files.isRegularFile(file));
        var state=journal().read(Files.readAllBytes(file),"client-a",instance);assertEquals(1,state.sequence());assertEquals(Set.of(contract),state.deleted());
        verify(db).update("UPDATE pilot_instance SET deletion_sequence=?,deletion_sha256=? WHERE id=1",1L,state.sha256());
    }
    @Test void deletionIntentSurvivesDatabaseRollbackAndNextRecordExtendsIt()throws Exception {
        source(0,PilotDeletionJournal.ZERO);journal().record(contract,"manual");String second=UUID.randomUUID().toString();
        journal().record(second,"retention");var state=journal().read(Files.readAllBytes(directory.resolve("deletions.jsonl")),"client-a",instance);
        assertEquals(2,state.sequence());assertEquals(Set.of(contract,second),state.deleted());assertEquals(3,state.prefixes().size());
    }
    @Test void missingTruncatedOrReplacedCommittedJournalFailsClosed()throws Exception {
        source(1,"a".repeat(64));assertEquals("DELETION_JOURNAL_UNAVAILABLE",assertThrows(ApiException.class,()->journal().record(contract,"manual")).code);
        assertFalse(Files.exists(directory.resolve("deletions.jsonl")));
        Files.writeString(directory.resolve("deletions.jsonl"),"");assertThrows(ApiException.class,()->journal().record(contract,"manual"));
        Files.write(directory.resolve("deletions.jsonl"),line(entry()));assertThrows(ApiException.class,()->journal().record(contract,"manual"));
        verify(db,never()).update(anyString(),any(),any());
    }
    @ParameterizedTest @CsvSource({"format,another-format","client_id,client-b","instance_id,wrong-instance",
            "sequence,2","previous_sha256,broken","contract_recovery_id,1","recorded_at,2099-01-01T00:00:00Z","reason,restore"})
    void rejectsInvalidRecordScopeSequenceTimeAndIdentity(String field,String value)throws Exception {
        var row=entry();row.put(field,field.equals("sequence")?Integer.parseInt(value):value);
        assertThrows(Exception.class,()->journal().read(line(row),"client-a",instance));
    }
    @Test void rejectsDuplicateUnknownBlankPartialAndInvalidUtf8Records()throws Exception {
        var row=entry();String valid=mapper.writeValueAsString(row);
        for(String text:List.of(valid,valid+"\n\n",valid.replace("\"format\":","\"extra\":0,\"format\":"),
                valid.replace("\"format\":","\"format\":\"duplicate\",\"format\":"),valid+" {}\n"))
            assertThrows(Exception.class,()->journal().read(text.getBytes(StandardCharsets.UTF_8),"client-a",instance));
        assertThrows(Exception.class,()->journal().read(new byte[]{(byte)0xff,10},"client-a",instance));
    }
    @Test void rejectsUnconfiguredOrUnwritableLocationWithoutDatabaseMutation(){
        var policy=new PilotSettings(true,"client-a",false,new ModelSettings("mock",null,null,null,false,false,null,null,0,0),"技术服务",90,false);
        assertThrows(ApiException.class,()->new PilotDeletionJournal(db,policy,mapper,"").record(contract,"manual"));
        assertThrows(ApiException.class,()->new PilotDeletionJournal(db,policy,mapper,directory.resolve("missing/records.jsonl").toString()).record(contract,"manual"));
        verifyNoInteractions(db);
    }
}

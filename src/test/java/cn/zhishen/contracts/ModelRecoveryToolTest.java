package cn.zhishen.contracts;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ModelRecoveryToolTest {
    @TempDir Path directory;
    Map<String,String> fixture()throws Exception{
        Path artifact=directory.resolve("candidate.jar"),model=directory.resolve("model.jsonl"),deletion=directory.resolve("deletion.jsonl"),configuration=directory.resolve("configuration.json");
        Files.writeString(artifact,"synthetic artifact hash fixture");Files.writeString(model,"");Files.writeString(deletion,"");
        var config=Map.of("environment","synthetic-test","client_id","client-a","pilot_instance_id",UUID.randomUUID().toString(),"expected_schema_version",19,
                "candidate_jar",artifact.toString(),"candidate_sha256",ModelRecoveryTool.fileHash(artifact),
                "source",Map.of("server_uuid",UUID.randomUUID().toString()),
                "restore",Map.of("host","127.0.0.1","port",0,"database","zhishen_restore_fixture","server_uuid",UUID.randomUUID().toString()));
        Files.writeString(configuration,ModelRecoveryTool.JSON.writeValueAsString(config));
        var args=new HashMap<String,String>();args.put("--configuration",configuration.toString());args.put("--artifact",artifact.toString());
        args.put("--model-journal",model.toString());args.put("--deletion-journal",deletion.toString());args.put("--model-sha",ModelRecoveryTool.fileHash(model));args.put("--deletion-sha",ModelRecoveryTool.fileHash(deletion));
        args.put("--model-at",Instant.now().toString());args.put("--deletion-at",Instant.now().toString());args.put("--minimum",Instant.now().minusSeconds(60).toString());args.put("--reference","DEMO-RECOVERY-001");return args;
    }
    @Test void validPinnedEmptyJournalsReachDatabaseScopeGateWithoutConnecting()throws Exception{
        assertEquals("RECOVERY_DATABASE_SCOPE_INVALID",assertThrows(ModelRecoveryTool.Failure.class,()->ModelRecoveryTool.run(fixture())).code);
    }
    @Test void alteredCandidateCannotRunEvenWithValidCheckpointFiles()throws Exception{
        var args=fixture();Files.writeString(Path.of(args.get("--artifact")),"changed candidate");
        assertEquals("RECOVERY_ARTIFACT_MISMATCH",assertThrows(ModelRecoveryTool.Failure.class,()->ModelRecoveryTool.run(args)).code);
    }
    @Test void missingOrChangedCheckpointIsNotAcceptedAsAnEmptyJournal()throws Exception{
        var args=fixture();Files.writeString(Path.of(args.get("--model-journal")),"changed record");
        assertEquals("RECOVERY_CHECKPOINT_DIGEST_MISMATCH",assertThrows(ModelRecoveryTool.Failure.class,()->ModelRecoveryTool.run(args)).code);
        Files.delete(Path.of(args.get("--model-journal")));
        assertEquals("RECOVERY_JOURNAL_MISSING_OR_INVALID",assertThrows(ModelRecoveryTool.Failure.class,()->ModelRecoveryTool.run(args)).code);
    }
    @Test void staleCheckpointAndUnsupportedSchemaAreExplicitlyRejected()throws Exception{
        var args=fixture();args.put("--model-at",Instant.now().minusSeconds(120).toString());
        assertEquals("RECOVERY_CHECKPOINT_STALE",assertThrows(ModelRecoveryTool.Failure.class,()->ModelRecoveryTool.run(args)).code);
        var config=(com.fasterxml.jackson.databind.node.ObjectNode)ModelRecoveryTool.JSON.readTree(Files.readString(Path.of(args.get("--configuration"))));config.put("expected_schema_version",17);
        Files.writeString(Path.of(args.get("--configuration")),config.toString());
        assertEquals("RECOVERY_SCHEMA_UNSUPPORTED",assertThrows(ModelRecoveryTool.Failure.class,()->ModelRecoveryTool.run(args)).code);
    }
    @Test void duplicateUnknownOrIncompleteArgumentsCannotSelectAnotherMode(){
        for(String[] args:List.of(new String[]{"--configuration","a","--configuration","b"},new String[]{"--unsafe","true"},new String[]{"--configuration"}))
            assertEquals("RECOVERY_ARGUMENTS_INVALID",assertThrows(ModelRecoveryTool.Failure.class,()->ModelRecoveryTool.arguments(args)).code);
    }
    @Test void checkpointHashUsesExactBytesIncludingNewline()throws Exception{
        Path file=directory.resolve("record.jsonl");Files.writeString(file,"{}\n",StandardCharsets.UTF_8);String digest=ModelRecoveryTool.fileHash(file);
        assertArrayEquals("{}\n".getBytes(StandardCharsets.UTF_8),ModelRecoveryTool.approvedFile(file.toString(),digest));Files.writeString(file,"{}");
        assertEquals("RECOVERY_CHECKPOINT_DIGEST_MISMATCH",assertThrows(ModelRecoveryTool.Failure.class,()->ModelRecoveryTool.approvedFile(file.toString(),digest)).code);
    }
}

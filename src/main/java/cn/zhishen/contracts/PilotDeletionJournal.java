package cn.zhishen.contracts;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import static cn.zhishen.contracts.Values.*;

/** Durable authorized deletion intents, written before the database deletion commits. */
@Component
public class PilotDeletionJournal {
    static final String ZERO="0".repeat(64),FORMAT="pilot-deletion-journal-v1";
    static final int MAX_BYTES=64*1024*1024,MAX_RECORDS=100000;
    private static final Set<String> FIELDS=Set.of("format","client_id","instance_id","sequence",
            "previous_sha256","contract_recovery_id","recorded_at","reason");
    private final Db db;private final PilotSettings pilot;private final String file;
    private final ObjectMapper mapper;
    record State(long sequence,String sha256,Map<Long,String> prefixes,Set<String> deleted) {}
    public PilotDeletionJournal(Db db,PilotSettings pilot,ObjectMapper mapper,
            @Value("${app.pilot.deletion-journal:}")String file){
        this.db=db;this.pilot=pilot;this.file=file;
        this.mapper=mapper.copy().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }
    static String hash(byte[] bytes)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    static String uuid(String value){
        if(value==null||!UUID.fromString(value).toString().equals(value))throw new IllegalArgumentException("Invalid canonical UUID");return value;
    }
    State read(byte[] bytes,String client,String instance)throws Exception {
        if(bytes.length>MAX_BYTES)throw new IllegalArgumentException("Journal too large");
        String body=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString();
        if(!body.isEmpty()&&!body.endsWith("\n"))throw new IllegalArgumentException("Incomplete journal record");
        long sequence=0;String previous=ZERO;var prefixes=new HashMap<Long,String>();prefixes.put(0L,ZERO);
        var deleted=new HashSet<String>();
        String[] lines=body.split("\n",-1);
        for(int index=0;index<lines.length-1;index++){
            String line=lines[index];
            JsonNode value=mapper.readTree(line);var names=new HashSet<String>();
            if(value==null||!value.isObject())throw new IllegalArgumentException("Invalid journal record");
            value.fieldNames().forEachRemaining(names::add);
            if(!names.equals(FIELDS)||!value.path("sequence").isIntegralNumber()||!value.path("sequence").canConvertToLong()
                    ||value.path("sequence").longValue()!=sequence+1||sequence>=MAX_RECORDS)throw new IllegalArgumentException("Journal sequence or fields invalid");
            for(String name:FIELDS)if(!name.equals("sequence")&&!value.path(name).isTextual())throw new IllegalArgumentException("Invalid journal value");
            if(!FORMAT.equals(value.path("format").asText())||!client.equals(value.path("client_id").asText())
                    ||!instance.equals(value.path("instance_id").asText())||!previous.equals(value.path("previous_sha256").asText())
                    ||!Set.of("manual","retention").contains(value.path("reason").asText()))throw new IllegalArgumentException("Journal scope or chain invalid");
            Instant time=Instant.parse(value.path("recorded_at").asText());
            if(time.isAfter(Instant.now().plusSeconds(300)))throw new IllegalArgumentException("Journal clock invalid");
            deleted.add(uuid(value.path("contract_recovery_id").asText()));
            previous=hash(line.getBytes(StandardCharsets.UTF_8));prefixes.put(++sequence,previous);
        }
        return new State(sequence,previous,prefixes,deleted);
    }
    /** Caller holds the contract lock and owns the surrounding database transaction. */
    public void record(String recoveryId,String reason){
        if(!pilot.enabled())return;
        try{
            Path path=Path.of(file);
            if(!path.isAbsolute()||!Files.isDirectory(path.getParent())||Files.isSymbolicLink(path))throw new IllegalArgumentException();
            var marker=db.one("SELECT client_id,instance_id,recovery_state,deletion_sequence,deletion_sha256 FROM pilot_instance WHERE id=1 FOR UPDATE");
            if(marker==null||!"ready".equals(marker.get("recovery_state"))||!pilot.configuredClientId().equals(marker.get("client_id")))throw new IllegalArgumentException();
            String instance=uuid((String)marker.get("instance_id"));uuid(recoveryId);
            long committed=num(marker.get("deletion_sequence"));
            if(committed>0&&!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))throw new IllegalArgumentException();
            try(var channel=FileChannel.open(path,StandardOpenOption.CREATE,StandardOpenOption.READ,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);var lock=channel.lock()){
                if(channel.size()>MAX_BYTES)throw new IllegalArgumentException();
                var buffer=ByteBuffer.allocate((int)channel.size());while(buffer.hasRemaining())if(channel.read(buffer)<0)throw new IllegalArgumentException();
                var state=read(buffer.array(),pilot.configuredClientId(),instance);
                if(!Objects.equals(state.prefixes().get(committed),marker.get("deletion_sha256"))||state.sequence()>=MAX_RECORDS)throw new IllegalArgumentException();
                var value=new LinkedHashMap<String,Object>();value.put("format",FORMAT);value.put("client_id",pilot.configuredClientId());
                value.put("instance_id",instance);value.put("sequence",state.sequence()+1);value.put("previous_sha256",state.sha256());
                value.put("contract_recovery_id",recoveryId);value.put("recorded_at",Instant.now().toString());value.put("reason",reason);
                if(!Set.of("manual","retention").contains(reason))throw new IllegalArgumentException();
                byte[] line=mapper.writeValueAsBytes(value);if(channel.size()+line.length+1>MAX_BYTES)throw new IllegalArgumentException();
                var append=ByteBuffer.wrap(Arrays.copyOf(line,line.length+1));append.put(line.length,(byte)'\n');
                channel.position(channel.size());while(append.hasRemaining())channel.write(append);channel.force(true);
                db.update("UPDATE pilot_instance SET deletion_sequence=?,deletion_sha256=? WHERE id=1",state.sequence()+1,hash(line));
            }
        }catch(Exception error){throw new ApiException(503,"DELETION_JOURNAL_UNAVAILABLE","删除安全记录不可用，合同尚未确认删除，请管理员核对独立日志");}
    }
}

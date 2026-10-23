package cn.zhishen.contracts.qa;

import cn.zhishen.contracts.Db;
import org.springframework.stereotype.Service;
import java.util.*;

/** Lazy paragraph index with MySQL ngram FULLTEXT (V25). Fulltext locates evidence only; conclusions never rest on it. */
@Service
public class QaFulltextIndex {
    private final Db db;
    public QaFulltextIndex(Db db){this.db=db;}
    public static final int MAX_PARAGRAPHS=120,MAX_CHARS=6000;
    public record Indexed(long versionId,long contractId,String content,String hash){}
    public record Hit(long versionId,int paragraphNo,String quote){}
    public record Result(Map<Long,List<Hit>> hits,String note){}
    public boolean ready(){try{db.count("SELECT COUNT(*) FROM qa_paragraph_index");return true;}catch(Exception e){return false;}}
    public Result search(List<Indexed> versions,String question){
        if(!ready())return new Result(Map.of(),"全文索引未就绪，未定位原文段落证据");
        Map<Long,List<Hit>> out=new LinkedHashMap<>();String note=null;
        List<String> segments=segments(question);
        for(var v:versions){
            if(v.content()==null||v.content().isBlank())continue;
            String ensure=ensure(v);
            if(ensure!=null){note=ensure;continue;}
            for(String segment:segments){
                try {
                    var rows=db.all("SELECT paragraph_no,content FROM qa_paragraph_index WHERE version_id=? AND MATCH(content) AGAINST(? IN NATURAL LANGUAGE MODE) LIMIT 5",v.versionId(),segment);
                    for(var row:rows){
                        String content=(String)row.get("content");
                        if(content==null||!content.contains(segment))continue;
                        out.computeIfAbsent(v.versionId(),k->new ArrayList<>()).add(new Hit(v.versionId(),((Number)row.get("paragraph_no")).intValue(),quote(content,segment)));
                    }
                } catch(Exception e) { note="段落证据检索不可用："+e.getClass().getSimpleName(); }
            }
        }
        if(segments.isEmpty()&&note==null)note="问题无可检索关键词，未做全文定位";
        return new Result(out,note);
    }
    private String ensure(Indexed v){
        try {
            var state=db.one("SELECT content_hash FROM qa_index_state WHERE version_id=?",v.versionId());
            if(state!=null&&Objects.equals(state.get("content_hash"),v.hash()))return null;
            String[] paragraphs=v.content().split("\n");
            if(paragraphs.length>MAX_PARAGRAPHS||v.content().length()>MAX_CHARS)return "版本超出 120 段/6000 字索引边界，未建立段落索引";
            db.update("DELETE FROM qa_paragraph_index WHERE version_id=?",v.versionId());
            for(int i=0;i<paragraphs.length;i++){
                String p=paragraphs[i].strip();
                if(p.isEmpty())continue;
                db.update("INSERT INTO qa_paragraph_index(version_id,contract_id,paragraph_no,content,indexed_at) VALUES(?,?,?,?,?)",v.versionId(),v.contractId(),i+1,p,Db.now());
            }
            db.update("INSERT INTO qa_index_state(version_id,content_hash,paragraph_count,indexed_at) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE content_hash=VALUES(content_hash),paragraph_count=VALUES(paragraph_count),indexed_at=VALUES(indexed_at)",v.versionId(),v.hash(),paragraphs.length,Db.now());
            return null;
        } catch(Exception e) { return "段落索引建立失败："+e.getClass().getSimpleName(); }
    }
    private static String quote(String content,String segment){
        int at=content.indexOf(segment);int from=Math.max(0,at-60),to=Math.min(content.length(),at+segment.length()+60);
        return content.substring(from,to);
    }
    private static List<String> segments(String question){
        List<String> out=new ArrayList<>();
        for(String s:question.split("[^\\p{L}\\p{N}]+")){String t=s.strip();if(t.length()>=2&&t.length()<=12)out.add(t);}
        return out;
    }
}

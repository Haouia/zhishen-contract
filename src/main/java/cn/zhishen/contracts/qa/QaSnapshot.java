package cn.zhishen.contracts.qa;

import cn.zhishen.contracts.Db;
import cn.zhishen.contracts.ReviewService;
import cn.zhishen.contracts.Values;
import org.springframework.stereotype.Service;
import java.util.*;

/** Version content hashing for historical-snapshot detection; same convention as review input_hash. */
@Service
public class QaSnapshot {
    private final Db db;private final ReviewService review;
    public QaSnapshot(Db db,ReviewService review){this.db=db;this.review=review;}
    public String hash(String content){return Values.sha(String.join("\n",review.normalizeParagraphs(Arrays.asList(content.split("\n")))));}
    public String currentHash(long versionId){var v=db.one("SELECT content FROM versions WHERE id=?",versionId);return v==null?null:hash((String)v.get("content"));}
}

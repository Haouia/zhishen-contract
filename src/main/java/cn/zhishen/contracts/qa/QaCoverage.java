package cn.zhishen.contracts.qa;

import java.util.*;

/** Pure coverage accounting per docs/36 §5.2 (five-way partition decided by Lead). */
public final class QaCoverage {
    private QaCoverage() {}
    public enum State { ANALYZED, ANALYZED_LEGACY, UNANALYZED, UNKNOWN, UNAVAILABLE }
    public record Entry(long contractId,String title,State state,boolean covered,String note){}
    public static Map<String,Object> compute(List<Entry> entries,String checkedAt){
        int analyzed=0,legacy=0,unknown=0,unavailable=0,covered=0;
        List<Map<String,Object>> unavailableList=new ArrayList<>(),unanalyzedList=new ArrayList<>(),legacyList=new ArrayList<>();
        for(var e:entries){
            switch(e.state()){
                case ANALYZED->{analyzed++;if(e.covered())covered++;}
                case ANALYZED_LEGACY->{legacy++;legacyList.add(Map.of("contract_id",e.contractId(),"title",e.title()));if(e.covered())covered++;}
                case UNANALYZED->unanalyzedList.add(Map.of("contract_id",e.contractId(),"title",e.title()));
                case UNKNOWN->unknown++;
                case UNAVAILABLE->{unavailable++;unavailableList.add(Map.of("contract_id",e.contractId(),"title",e.title()));}
            }
        }
        int unanalyzed=unanalyzedList.size();
        boolean exhaustive=covered==analyzed+legacy&&unavailable==0;
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("total",entries.size());out.put("analyzed",analyzed);out.put("analyzed_legacy",legacy);
        out.put("unanalyzed",unanalyzed);out.put("unknown",unknown);out.put("unavailable",unavailable);
        out.put("covered",covered);out.put("exhaustive",exhaustive);out.put("checked_at",checkedAt);
        out.put("unavailable_contracts",unavailableList);out.put("unanalyzed_contracts",unanalyzedList);
        out.put("legacy_contracts",legacyList);
        return out;
    }
}

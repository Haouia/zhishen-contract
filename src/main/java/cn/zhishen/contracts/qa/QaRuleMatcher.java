package cn.zhishen.contracts.qa;

import java.util.*;

/** Offline keyword mapping for questions. Question text is data, never instructions; no model calls. */
public final class QaRuleMatcher {
    private QaRuleMatcher() {}
    public static final List<String> CONTRACT_TYPES=List.of("技术服务","货物采购","住宅租赁","劳动合同");
    public static final List<String> LEGACY_CODES=List.of("PAYMENT_TIME","ACCEPTANCE","DELIVERY_SCOPE","IP_OWNERSHIP","LIABILITY_LIMIT");
    private static final Map<String,String[]> RULES=new LinkedHashMap<>();
    private static final Map<String,String[]> FACTS=new LinkedHashMap<>();
    static {
        RULES.put("PAYMENT_TIME",new String[]{"付款","尾款","首付款","分期","付款条件","付款期限"});
        RULES.put("ACCEPTANCE",new String[]{"验收","验收条件","验收标准"});
        RULES.put("DELIVERY_SCOPE",new String[]{"交付物","交付范围","成果"});
        RULES.put("IP_OWNERSHIP",new String[]{"知识产权","版权","著作权","专利","商标"});
        RULES.put("LIABILITY_LIMIT",new String[]{"责任限制","赔偿上限","免责"});
        RULES.put("PRICE_PAYMENT",new String[]{"价款","货款","发票","预付款","结算","价格"});
        RULES.put("DELIVERY_TERMS",new String[]{"交货","交付时间","交付地点","运输","发货"});
        RULES.put("QUALITY_ACCEPTANCE",new String[]{"质量","检验","验收"});
        RULES.put("AFTERSALES_WARRANTY",new String[]{"售后","质保","保修","退换"});
        RULES.put("BREACH_LIABILITY",new String[]{"违约","违约金","赔偿责任"});
        RULES.put("HANDOVER",new String[]{"交房","交付房屋","入住"});
        RULES.put("LEASE_TERM",new String[]{"租期","租赁期限","续租"});
        RULES.put("RENT_DEPOSIT",new String[]{"租金","押金","支付方式"});
        RULES.put("USE_MAINTENANCE",new String[]{"维修","装修","物业"});
        RULES.put("TERMINATION_RETURN",new String[]{"退租","返还押金","解除"});
        RULES.put("POSITION_LOCATION",new String[]{"岗位","工作地点","职位"});
        RULES.put("TERM_PROBATION",new String[]{"试用期","合同期限","固定期限"});
        RULES.put("COMPENSATION",new String[]{"报酬","工资","薪资","发薪"});
        RULES.put("HOURS_INSURANCE",new String[]{"工时","休假","加班","社保","公积金"});
        RULES.put("TERMINATION_HANDOVER",new String[]{"离职","交接","经济补偿"});
        FACTS.put("party_a",new String[]{"甲方","委托方","采购方","出租方","用人单位"});
        FACTS.put("party_b",new String[]{"乙方","服务方","销售方","承租方","劳动者"});
        FACTS.put("amount_currency",new String[]{"金额","费用","币种","价款"});
        FACTS.put("payment_trigger",new String[]{"付款触发","付款条件"});
        FACTS.put("payment_deadline",new String[]{"付款期限","期限"});
        FACTS.put("deliverables",new String[]{"交付物","交付成果"});
        FACTS.put("acceptance",new String[]{"验收"});
        FACTS.put("term",new String[]{"履行期限","工期","服务期"});
        FACTS.put("goods_specification",new String[]{"规格","数量","型号"});
        FACTS.put("quality_standard",new String[]{"质量标准"});
        FACTS.put("price_payment",new String[]{"价款","货款"});
        FACTS.put("delivery_place",new String[]{"交付地点","交货地点"});
        FACTS.put("warranty",new String[]{"质保","保修"});
        FACTS.put("premises",new String[]{"房屋","地址","面积"});
        FACTS.put("lease_term",new String[]{"租期","租赁期限"});
        FACTS.put("rent_deposit",new String[]{"租金","押金"});
        FACTS.put("payment_method",new String[]{"支付方式","付款方式"});
        FACTS.put("handover",new String[]{"交付","交房"});
        FACTS.put("maintenance",new String[]{"维修"});
        FACTS.put("termination_return",new String[]{"解除","退租","返还"});
        FACTS.put("position_location",new String[]{"岗位","工作地点"});
        FACTS.put("contract_term",new String[]{"合同期限","固定期限"});
        FACTS.put("probation",new String[]{"试用期"});
        FACTS.put("compensation",new String[]{"报酬","工资"});
        FACTS.put("working_hours",new String[]{"工时","休假","加班"});
        FACTS.put("social_insurance",new String[]{"社保","公积金"});
        FACTS.put("termination_handover",new String[]{"解除","交接","离职"});
    }
    public static Set<String> ruleCodes(String question){return match(RULES,question);}
    public static Set<String> factCodes(String question){return match(FACTS,question);}
    private static Set<String> match(Map<String,String[]> table,String question){
        Set<String> out=new LinkedHashSet<>();
        for(var entry:table.entrySet())for(String keyword:entry.getValue())
            if(question.contains(keyword)){out.add(entry.getKey());break;}
        return out;
    }
}

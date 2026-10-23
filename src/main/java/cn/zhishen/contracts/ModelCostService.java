package cn.zhishen.contracts;

import java.math.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import static cn.zhishen.contracts.Values.*;

/** Explicit manual pricing; this is not a supplier billing API or a charge guarantee. */
@Service
public class ModelCostService {
    private final Db db; private final boolean enabled;private final PilotModelJournal journal;
    private final BigDecimal inputPrice,outputPrice,dailyLimit;
    private static final BigDecimal MILLION=new BigDecimal("1000000");
    public ModelCostService(Db db,PilotModelJournal journal,@Value("${review.cost-enabled:false}")boolean enabled,
        @Value("${review.input-price-per-million:0}")BigDecimal inputPrice,
        @Value("${review.output-price-per-million:0}")BigDecimal outputPrice,
        @Value("${review.daily-amount-limit:10}")BigDecimal dailyLimit){
        this.db=db;this.journal=journal;this.enabled=enabled;this.inputPrice=inputPrice;this.outputPrice=outputPrice;this.dailyLimit=dailyLimit;
        for(var value:List.of(inputPrice,outputPrice,dailyLimit))if(value.signum()<0||value.compareTo(MILLION)>0||value.scale()>6)throw new IllegalArgumentException("Invalid manual model pricing");
        if(enabled&&(dailyLimit.signum()==0||inputPrice.max(outputPrice).signum()==0))throw new IllegalArgumentException("Cost budget requires explicit prices and positive daily limit");
    }
    public Map<String,Object> configuration(){return Map.of("enabled",enabled,"currency","CNY","input_per_million",inputPrice,"output_per_million",outputPrice,"daily_limit",dailyLimit);}
    public void requireKnownAnalysisCosts(boolean campaign){
        if(campaign&&!db.all("SELECT l.attempt_id FROM model_cost_ledger l JOIN review_attempts a ON a.id=l.attempt_id WHERE a.task_kind='AI_ANALYSIS' AND l.status='UNRESOLVED' FOR UPDATE").isEmpty())
            throw new ApiException(429,"AI_VALIDATION_COST_UNRESOLVED","存在未核定的 AI 调用费用，请先核对供应商账单；未发送后续请求");
    }
    private static BigDecimal cost(long tokens,BigDecimal price){return price.multiply(BigDecimal.valueOf(tokens)).divide(MILLION,8,RoundingMode.CEILING);}
    /** Caller holds the cross-worker runtime lock. Token reservation is rolled back if this fails. */
    public void reserve(long aid,long uid,String day,long tokens,boolean real){
        if(!enabled||!real)return;
        BigDecimal reservation=cost(tokens,inputPrice.max(outputPrice));
        var row=db.one("SELECT COALESCE(SUM(GREATEST(reserved_amount,COALESCE(estimated_amount,0),COALESCE(actual_amount,0))),0) amount FROM model_cost_ledger WHERE user_id=? AND usage_date=?",uid,day);
        if(new BigDecimal(row.get("amount").toString()).add(reservation).compareTo(dailyLimit)>0)throw new ApiException(429,"MODEL_DAILY_AMOUNT_BUDGET","今日模型金额预算不足，未发送请求");
        db.update("INSERT INTO model_cost_ledger(attempt_id,user_id,usage_date,input_price,output_price,reserved_amount,status,created_at,updated_at) VALUES(?,?,?,?,?,?,'RESERVED',?,?)",aid,uid,day,inputPrice,outputPrice,reservation,Db.now(),Db.now());
    }
    public void settle(long aid,boolean ambiguous){
        var a=db.one("SELECT prompt_tokens,completion_tokens,total_tokens FROM review_attempts WHERE id=?",aid);
        var ledger=db.one("SELECT * FROM model_cost_ledger WHERE attempt_id=? FOR UPDATE",aid);
        if(a==null||ledger==null||!"RESERVED".equals(ledger.get("status")))return;
        BigDecimal estimate=null;
        if(!ambiguous&&a.get("prompt_tokens") instanceof Number prompt&&a.get("completion_tokens") instanceof Number completion&&a.get("total_tokens") instanceof Number total&&prompt.longValue()>=0&&completion.longValue()>=0&&prompt.longValue()+completion.longValue()==total.longValue())
            estimate=cost(prompt.longValue(),new BigDecimal(ledger.get("input_price").toString())).add(cost(completion.longValue(),new BigDecimal(ledger.get("output_price").toString())));
        db.update("UPDATE model_cost_ledger SET estimated_amount=?,status=?,updated_at=? WHERE attempt_id=?",estimate,estimate==null?"UNRESOLVED":"ESTIMATED",Db.now(),aid);
    }
    private void admin(Map<String,Object>u){if(!"admin".equals(u.get("role")))throw new ApiException(403,"需要管理员权限");}
    public Map<String,Object> summary(Map<String,Object>u){
        admin(u);return Map.of("configuration",configuration(),"days",db.all("SELECT usage_date,user_id,currency,SUM(reserved_amount) reserved_amount,SUM(estimated_amount) estimated_amount,SUM(actual_amount) actual_amount,SUM(status='UNRESOLVED') unresolved FROM model_cost_ledger GROUP BY usage_date,user_id,currency ORDER BY usage_date DESC,user_id LIMIT 100"),"ledger",db.all("SELECT * FROM model_cost_ledger ORDER BY attempt_id DESC LIMIT 200"),"bills",db.all("SELECT * FROM model_bill_records ORDER BY id DESC LIMIT 200"));
    }
    public Map<String,Object> reconcile(Map<String,Object>u,long aid,Map<String,Object>d){
        admin(u);String reference=text(d,"reference",100,true),reason=text(d,"reason",500,true),amountText=text(d,"amount",30,true);
        if(!reference.matches("[A-Za-z0-9_.:/-]{1,100}")||!amountText.matches("[0-9]{1,7}(?:\\.[0-9]{1,8})?"))throw new ApiException(400,"账单编号或金额格式无效");
        BigDecimal amount=new BigDecimal(amountText);if(amount.compareTo(MILLION)>0)throw new ApiException(400,"金额超出范围");
        var ledger=db.one("SELECT * FROM model_cost_ledger WHERE attempt_id=? FOR UPDATE",aid);
        if(ledger==null)throw new ApiException(404,"金额流水不存在；历史未启用金额预算的调用不可伪造价格");
        if("RESERVED".equals(ledger.get("status")))throw new ApiException(409,"调用尚未结算，不能核对账单");
        var bill=db.one("SELECT * FROM model_bill_records WHERE attempt_id=?",aid);
        if(bill!=null){if(reference.equals(bill.get("reference"))&&amount.compareTo(new BigDecimal(bill.get("amount").toString()))==0&&reason.equals(bill.get("reason")))return ok();throw new ApiException(409,"此调用已有不可覆盖的核对记录");}
        if(db.count("SELECT COUNT(*) FROM model_bill_records WHERE reference=?",reference)>0)throw new ApiException(409,"账单编号已使用");
        var recordedAt=journal.bill(aid,u,reference,amount,reason);
        db.update("INSERT INTO model_bill_records(attempt_id,reference,amount,reason,actor_id,created_at,actor_recovery_id,reason_sha256) VALUES(?,?,?,?,?,?,?,?)",aid,reference,amount,reason,u.get("id"),recordedAt,u.get("recovery_id"),sha(reason));
        db.update("UPDATE model_cost_ledger SET actual_amount=?,status='RECONCILED',updated_at=? WHERE attempt_id=?",amount,Db.now(),aid);
        db.audit(num(u.get("id")),"核对模型账单",aid);return ok();
    }
}

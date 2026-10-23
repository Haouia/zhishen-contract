package cn.zhishen.contracts;

import java.util.*;
import org.springframework.stereotype.Service;
import static cn.zhishen.contracts.Values.*;

/** A local demonstration outline, not an approved legal contract template. */
@Service
public class DraftService {
    public static final String TEMPLATE = "SERVICE_DEMO_V1";
    private static final Map<String,String> FIELDS = new LinkedHashMap<>();
    static {
        FIELDS.put("party_a","委托方");FIELDS.put("party_b","服务方");
        FIELDS.put("scope","服务内容");FIELDS.put("deliverables","交付成果");
        FIELDS.put("fee","费用及币种");FIELDS.put("payment","付款安排");
        FIELDS.put("term","履行期限");FIELDS.put("acceptance","验收方式");
    }
    public Map<String,Object> generate(Map<String,Object> u,Map<String,Object> d) {
        if("reviewer".equals(u.get("role")))throw new ApiException(403,"复核员不能起草合同");
        String category=choice(d,"category","网站开发","设计服务","技术服务");
        var lines=new ArrayList<String>();var missing=new ArrayList<String>();
        lines.add("【演示草稿｜"+category+"服务】");
        lines.add("起草结构："+TEMPLATE+"（仅供本机流程演示，未经法律审核）");
        for(var field:FIELDS.entrySet()) {
            String value=text(d,field.getKey(),300,false);
            if(value.codePoints().anyMatch(c->Character.isISOControl(c)||Character.getType(c)==Character.LINE_SEPARATOR||Character.getType(c)==Character.PARAGRAPH_SEPARATOR))
                throw new ApiException(400,field.getValue()+" 只能填写单行文字");
            if(value.isEmpty()){missing.add(field.getValue());value="【待填写："+field.getValue()+"】";}
            lines.add(field.getValue()+"："+value);
        }
        lines.add("待人工补充与核对：双方权利义务、违约责任、争议解决及签署信息；本草稿不可直接签署。");
        return Map.of("template_id",TEMPLATE,"category",category,"title",category+"服务合同 · 演示草稿","content",String.join("\n",lines),"missing",missing);
    }
}

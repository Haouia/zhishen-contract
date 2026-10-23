package cn.zhishen.contracts.drafting;

import cn.zhishen.contracts.ApiException;
import java.util.*;

/**
 * 四类合同类型、角色对与事实问题目录的集中常量（对齐 R1 docs/35 §3.1/§3.2）。
 * contract_type/our_role 中文取值与 R1 的 contracts.contract_type/our_role 完全一致。
 */
public final class DraftingTypes {
    private DraftingTypes() {}

    /** 正文生成规则版本（与 R1 的 r1-rule-v1 同风格命名体系）。 */
    public static final String RULE_VERSION = "r3-draft-v1";

    public record Role(String role, String side, String factKey) {}
    public record Fact(String key, String label, String kind, String question, List<String> options) {}
    public record Type(String code, String label, String templateId, List<Role> roles, List<Fact> facts) {}

    public static final List<Type> TYPES = List.of(
        new Type("TECH_SERVICE", "技术服务", "TECH_SERVICE-r3-draft-v1",
            List.of(new Role("委托方", "PARTY_A", "party_a"), new Role("服务方", "PARTY_B", "party_b")),
            List.of(
                new Fact("party_a", "委托方", "TEXT", "委托方（甲方）全称？", List.of()),
                new Fact("party_b", "服务方", "TEXT", "服务方（乙方）全称？", List.of()),
                new Fact("amount_currency", "费用及币种", "AMOUNT", "费用总额与币种？（如：人民币 80,000 元）", List.of("人民币", "美元")),
                new Fact("payment_trigger", "付款触发条件", "ARRANGEMENT", "什么条件触发付款？（如：验收通过后 10 个工作日内）", List.of()),
                new Fact("payment_deadline", "付款期限", "DATE", "最晚付款日期？（如：2026-12-31）", List.of()),
                new Fact("deliverables", "交付成果", "TEXT", "交付成果有哪些？（可含服务内容简述）", List.of()),
                new Fact("acceptance", "验收方式", "ARRANGEMENT", "验收标准与方式？（试运行天数、验收流程）", List.of("书面验收", "试用验收")),
                new Fact("term", "履行期限", "ARRANGEMENT", "服务履行期限？（起止日期或周期）", List.of())
            )),
        new Type("GOODS_PURCHASE", "货物采购", "GOODS_PURCHASE-r3-draft-v1",
            List.of(new Role("采购方", "PARTY_A", "party_a"), new Role("销售方", "PARTY_B", "party_b")),
            List.of(
                new Fact("party_a", "采购方", "TEXT", "采购方（甲方）全称？", List.of()),
                new Fact("party_b", "销售方", "TEXT", "销售方（乙方）全称？", List.of()),
                new Fact("goods_specification", "货物规格数量", "TEXT", "采购货物的名称、规格与数量？", List.of()),
                new Fact("quality_standard", "质量标准", "TEXT", "质量标准或技术要求？（国标号/样品/检验依据）", List.of()),
                new Fact("price_payment", "价款付款", "AMOUNT", "价款总额、币种与付款安排？（含税/预付款比例/尾款条件）", List.of("人民币", "美元")),
                new Fact("delivery_place", "交付时间地点", "ARRANGEMENT", "交付时间、地点与运输方式？", List.of()),
                new Fact("acceptance", "验收", "ARRANGEMENT", "验收标准与期限？（验收期、异议期）", List.of("书面验收", "抽样验收")),
                new Fact("warranty", "质保", "ARRANGEMENT", "质保期限与售后方式？", List.of())
            )),
        new Type("HOUSING_LEASE", "住宅租赁", "HOUSING_LEASE-r3-draft-v1",
            List.of(new Role("出租方", "PARTY_A", "party_a"), new Role("承租方", "PARTY_B", "party_b")),
            List.of(
                new Fact("party_a", "出租方", "TEXT", "出租方（甲方）姓名或名称？", List.of()),
                new Fact("party_b", "承租方", "TEXT", "承租方（乙方）姓名或名称？", List.of()),
                new Fact("premises", "房屋", "TEXT", "房屋坐落、面积与交付状况？", List.of()),
                new Fact("lease_term", "租期", "ARRANGEMENT", "租赁期限？（起止日期）", List.of()),
                new Fact("rent_deposit", "租金押金", "AMOUNT", "租金标准、币种与押金？（如：人民币 4,500 元/月，押金一个月租金）", List.of("人民币")),
                new Fact("payment_method", "支付", "ARRANGEMENT", "租金支付方式与期限？（按月/季付，支付日）", List.of("按月支付", "按季支付")),
                new Fact("handover", "交付", "ARRANGEMENT", "房屋交付时间与水电燃气交接？", List.of()),
                new Fact("maintenance", "维修", "ARRANGEMENT", "房屋及设施维修责任如何划分？", List.of()),
                new Fact("termination_return", "解除返还", "ARRANGEMENT", "提前解除条件与退租返还约定？", List.of())
            )),
        new Type("LABOR_CONTRACT", "劳动合同", "LABOR_CONTRACT-r3-draft-v1",
            List.of(new Role("用人单位", "PARTY_A", "party_a"), new Role("劳动者", "PARTY_B", "party_b")),
            List.of(
                new Fact("party_a", "用人单位", "TEXT", "用人单位全称？", List.of()),
                new Fact("party_b", "劳动者", "TEXT", "劳动者姓名与身份证件号？（证件号可留待填写）", List.of()),
                new Fact("position_location", "岗位地点", "TEXT", "工作岗位与工作地点？", List.of()),
                new Fact("contract_term", "合同期限", "ARRANGEMENT", "合同期限？（固定期限起止日期/无固定期限）", List.of("固定期限", "无固定期限")),
                new Fact("probation", "试用", "ARRANGEMENT", "试用期时长？（按合同期限法定期限内）", List.of()),
                new Fact("compensation", "报酬支付", "AMOUNT", "劳动报酬、币种与发放时间？（月薪/计件，含构成与发放日）", List.of("人民币")),
                new Fact("working_hours", "工时休假", "ARRANGEMENT", "工时制度与休息休假安排？", List.of("标准工时制", "综合计算工时制")),
                new Fact("social_insurance", "社保", "ARRANGEMENT", "社会保险与住房公积金缴纳？", List.of()),
                new Fact("termination_handover", "解除交接", "ARRANGEMENT", "解除条件与工作交接约定？", List.of())
            ))
    );

    public static Type require(String contractType) {
        var found = TYPES.stream().filter(t -> t.label().equals(contractType)).findFirst();
        if (found.isEmpty()) throw new ApiException(400, "CONTRACT_TYPE_UNSUPPORTED", "合同类型不支持，可选：技术服务/货物采购/住宅租赁/劳动合同");
        return found.get();
    }

    public static Role requireRole(Type type, String role) {
        var found = type.roles().stream().filter(r -> r.role().equals(role)).findFirst();
        if (found.isEmpty()) throw new ApiException(400, "CONTRACT_ROLE_UNSUPPORTED", "我方角色不属于该合同类型");
        return found.get();
    }

    public static Fact requireFact(Type type, String key) {
        var found = type.facts().stream().filter(f -> f.key().equals(key)).findFirst();
        if (found.isEmpty()) throw new ApiException(400, "FACT_KEY_UNSUPPORTED", "事实字段不属于该合同类型");
        return found.get();
    }

    /** 旧 contracts.category 门禁（PilotSettings）只认 网站开发/设计服务/技术服务/其他；保存时先映射，事务内回写真实四类名。 */
    public static String legacyCategory(String contractType) {
        return "技术服务".equals(contractType) ? "技术服务" : "其他";
    }
}

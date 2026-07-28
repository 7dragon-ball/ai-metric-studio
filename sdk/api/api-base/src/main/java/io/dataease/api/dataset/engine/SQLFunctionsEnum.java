package io.dataease.api.dataset.engine;

/**
 * @Author Junjun
 */
public enum SQLFunctionsEnum {
    // 文本 — Calcite / SQL 标准
    SUBSTRING("SUBSTRING", "SUBSTRING(s,n,len)", 0, "获取从字符串s中的第n个位置开始长度为len的字符串", false),
    CHAR_LENGTH("CHAR_LENGTH", "CHAR_LENGTH(s)", 0, "返回字符串s的字符长度", false),
    LOWER("LOWER", "LOWER(s)", 0, "将字符串s转为小写", false),
    UPPER("UPPER", "UPPER(s)", 0, "将字符串s转为大写", false),
    TRIM("TRIM", "TRIM(BOTH FROM s)", 0, "去除字符串s两端空白", false),
    // 数值 — Calcite / SQL 标准
    ABS("ABS", "ABS(x)", 2, "返回x的绝对值", false),
    CEIL("CEIL", "CEIL(x)", 2, "返回不小于x的最小整数", false),
    FLOOR("FLOOR", "FLOOR(x)", 2, "返回不大于x的最大整数", false),
    ROUND1("ROUND", "ROUND(x)", 2, "返回离x最近的整数", false),
    ROUND2("ROUND", "ROUND(x,y)", 2, "保留x小数点后y位的值，但截断时要进行四舍五入", false),
    MOD("MOD", "MOD(x,y)", 2, "返回x除以y的余数", false),
    POWER("POWER", "POWER(x,y)", 2, "返回x的y次幂", false),
    SQRT("SQRT", "SQRT(x)", 2, "返回x的平方根", false),
    SIGN("SIGN", "SIGN(x)", 2, "返回x的符号：负为-1，零为0，正为1", false),
    // 条件 / 空值 — Calcite / SQL 标准
    COALESCE("COALESCE", "COALESCE(x,y)", 3, "若x为NULL则返回y，否则返回x", false),
    NULLIF("NULLIF", "NULLIF(x,y)", 3, "若x与y相等则返回NULL，否则返回x", false);
    // 不含聚合（COUNT/SUM/AVG/MAX/MIN）：预览/物化不生效
    // 不含方言专用（YEAR/REPLACE/IFNULL 等）：仅保留 Calcite SQL 标准可跨源使用的函数

    private String name;// 显示名
    private String func;// 表达式
    private int type;// 0文本，1时间，2数值，3逻辑，4聚合
    private String desc;// 描述
    private boolean isCustom;// 是否de自定义

    SQLFunctionsEnum(String name, String func, int type, String desc, boolean isCustom) {
        this.name = name;
        this.func = func;
        this.type = type;
        this.desc = desc;
        this.isCustom = isCustom;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getFunc() {
        return func;
    }

    public void setFunc(String func) {
        this.func = func;
    }

    public int getType() {
        return type;
    }

    public void setType(int type) {
        this.type = type;
    }

    public String getDesc() {
        return desc;
    }

    public void setDesc(String desc) {
        this.desc = desc;
    }

    public boolean isCustom() {
        return isCustom;
    }

    public void setCustom(boolean custom) {
        isCustom = custom;
    }
}

package com.fongmi.hiker.constants;

import com.alibaba.fastjson.serializer.SimplePropertyPreFilter;

/** 与 hiker 原实现一致：序列化规则进 JS 时剔除持久层框架的内部字段。 */
public final class JSONPreFilter {

    private JSONPreFilter() {
    }

    public static SimplePropertyPreFilter getSimpleFilter() {
        SimplePropertyPreFilter filter = new SimplePropertyPreFilter();
        filter.getExcludes().add("saved");
        filter.getExcludes().add("order");
        filter.getExcludes().add("id");
        filter.getExcludes().add("gmtCreate");
        filter.getExcludes().add("gmtModified");
        filter.getExcludes().add("lastUseTime");
        filter.getExcludes().add("pinYin");
        return filter;
    }
}

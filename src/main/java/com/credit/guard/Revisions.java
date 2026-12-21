package com.credit.guard;

import static com.credit.support.Support.json;
import static com.credit.support.Support.sha;

import java.util.List;
import java.util.TreeSet;

/** 修订停滞检测：连续多次产出相同签名即判定为卡住，用于重试终止。 */
public class Revisions {
    private String last = "";
    private int repeats;

    /** 记录本次产出，返回是否已连续 3 次无实质变化。 */
    public boolean stalled(String report, List<String> errors) {
        var signature = sha(report.replaceAll("\\s+", "") + "\n" + json(new TreeSet<>(errors)));
        repeats = signature.equals(last) ? repeats + 1 : 0;
        last = signature;
        return repeats >= 3;
    }
}

package com.yt.ai.domain.translation.adapter.repository;

import com.yt.ai.types.enums.EdiEnum;

/** 出站控制号分配。必须在调用方的数据库事务内使用行锁递增。 */
public interface IControlNumberRepository {

    /**
     * 取出并递增下一个控制号。
     * ISA 返回 9 位、GS/ST 返回去掉前导零的数字字符串（写出时再按段宽左补零）。
     */
    long next(String partnerCode, EdiEnum.Direction direction, EdiEnum.ControlNumberType type);
}

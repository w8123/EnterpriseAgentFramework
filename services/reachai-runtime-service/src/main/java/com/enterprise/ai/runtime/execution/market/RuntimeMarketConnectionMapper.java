package com.enterprise.ai.runtime.execution.market;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface RuntimeMarketConnectionMapper extends BaseMapper<RuntimeMarketConnection> {
    @Select("SELECT * FROM runtime_market_connection WHERE id = #{id} FOR UPDATE")
    RuntimeMarketConnection lock(@Param("id") long id);

    // A separate statement avoids MyBatis returning the cached pre-catalog selectById result.
    @Select("SELECT * FROM runtime_market_connection WHERE id = #{id}")
    RuntimeMarketConnection reread(@Param("id") long id);
}

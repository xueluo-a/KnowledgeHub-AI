package com.knowledgehub.knowledge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.knowledgehub.knowledge.entity.KbMember;
import org.apache.ibatis.annotations.Mapper;

/**
 * kb_members 表数据访问。
 * 只有"按 kbId + userId 取一行"这类简单条件查询，BaseMapper + LambdaQueryWrapper 足够，
 * 不额外写 XML。
 */
@Mapper
public interface KbMemberMapper extends BaseMapper<KbMember> {
}

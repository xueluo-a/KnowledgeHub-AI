package com.knowledgehub.evaluation.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.knowledgehub.evaluation.entity.EvaluationRun;
import org.apache.ibatis.annotations.Mapper;

/**
 * evaluation_runs 数据访问。
 *
 * 为什么这个模块一个 XML 都没有：
 *   本模块的查询全部是"等值条件 + 主键"这一种形态：
 *     列表     WHERE kb_id = ? ORDER BY id DESC LIMIT ?
 *     单项     WHERE id = ?
 *     更新     WHERE id = ?（单执行者，不需要 CAS）
 *   没有软删除过滤（表本来就没有 deleted 列）、没有手写排序白名单
 *   （只按 id 排，不开放 sortBy）、没有需要 SQL 里做自增的列。
 *   第 3/5 周之所以必须手写 XML，是因为那里恰恰相反：每一条都要带 deleted = 0、
 *   每一条状态变更都要把"期望的当前状态"写进 WHERE 做 CAS。
 *   结论：XML 不是"规范"，是"表达力不够时的补充手段"。这里 Wrapper 够用，
 *   多写 XML 只会多一份需要和实体字段同步维护的代码。
 */
@Mapper
public interface EvaluationRunMapper extends BaseMapper<EvaluationRun> {
}

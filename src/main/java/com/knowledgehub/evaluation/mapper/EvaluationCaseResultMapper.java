package com.knowledgehub.evaluation.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.knowledgehub.evaluation.entity.EvaluationCaseResult;
import org.apache.ibatis.annotations.Mapper;

/**
 * evaluation_case_results 数据访问。
 *
 * 为什么没有 batchInsert：
 *   60 行逐条 insert 是 60 次主键回填往返，在这个场景里根本不是瓶颈
 *   （一次检索要几十毫秒，一次 insert 是亚毫秒级），而批量插入会失去
 *   "某一行插失败时其他行已经落库"的可见性——而那种可见性恰恰是本周想要的：
 *   运行中途失败时，能看出它跑到第几题。
 *   document_chunks 用批量插入，是因为那里一次要插几百行且必须原子；
 *   这里行数少、不要求原子。同一个技术手段在两个场景下的结论可以不同。
 */
@Mapper
public interface EvaluationCaseResultMapper extends BaseMapper<EvaluationCaseResult> {
}

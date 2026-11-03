package com.knowledgehub.document.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.knowledgehub.document.entity.Document;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

/**
 * documents 表数据访问。
 *
 * 这里的方法有三个共同点，都是本周设计的结果：
 *   1) 所有写状态的 SQL 都手写，不用 Wrapper——状态变更必须带"期望的当前状态"做条件
 *      更新（CAS），Wrapper 能写出来但很难一眼看出这是并发控制而不是普通更新。
 *   2) 所有手写 SQL 都显式带 deleted = 0——@TableLogic 只作用于 MyBatis-Plus 自动生成的
 *      SQL，手写 XML 它完全不参与，忘了就是"已删除的文档还能被改状态"。
 *   3) 所有手写 SQL 都显式写 updated_at——MetaObjectHandler 只在有实体的自动填充钩子上触发，
 *      纯 SQL 更新不会走它，漏掉的话 updated_at 永远停在创建时间。
 */
@Mapper
public interface DocumentMapper extends BaseMapper<Document> {

    /**
     * 分页查询某知识库下的文档。
     *
     * @param orderByClause 已由 SortResolver 白名单校验过的片段（不含兜底列）
     */
    IPage<Document> selectPageInKb(
            IPage<Document> page,
            @Param("kbId") Long kbId,
            @Param("status") String status,
            @Param("keyword") String keyword,
            @Param("orderByClause") String orderByClause);

    /**
     * 条件更新状态（CAS）。影响行数为 1 表示抢到了这次迁移，为 0 表示当前状态已不是 expected。
     *
     * 为什么不用"先 select 再 update by id"：
     *   两个 worker 同时读到 PROCESSING，然后都写 INDEXING，就会重复写索引——
     *   而"读到什么"和"写回时状态还是不是那个值"是两件事，只有把期望状态放进 WHERE
     *   才能让数据库替我们做原子判断。这是本周最重要的并发控制点。
     *
     * errorCode / errorMessage 每次都会覆盖（成功迁移时传 null 即清空），
     * 否则 FAILED → QUEUED 重试后，文档会一直挂着上一次的失败原因。
     */
    int compareAndSetStatus(
            @Param("id") Long id,
            @Param("expected") String expected,
            @Param("target") String target,
            @Param("errorCode") String errorCode,
            @Param("errorMessage") String errorMessage,
            @Param("updatedAt") LocalDateTime updatedAt);

    /**
     * 删除的最后一步：把状态置为 DELETED，同时写入逻辑删除标记。
     *
     * 为什么状态变更和逻辑删除必须写在同一条 SQL 里：
     *   逻辑删除会写入 deleted = id，而其余自定义 SQL 都带 deleted = 0 条件，
     *   一旦先把行标成删除，后面再想改状态就再也匹配不到这一行了。
     *   两条语句合成一条，既避免了顺序陷阱，也省一次往返。
     */
    int finishDelete(
            @Param("id") Long id,
            @Param("deleting") String deleting,
            @Param("deleted") String deleted,
            @Param("updatedAt") LocalDateTime updatedAt);

    /**
     * 级联软删除某知识库下的全部文档，返回受影响行数。
     *
     * 用一条批量 UPDATE 而不是查出 id 列表再逐条删：
     *   知识库有上千文档时，逐条删就是上千次往返；批量 UPDATE 一次搞定。
     *   代价是拿不到"具体删了哪些 id"，但这里不需要——级联删除不对外汇报明细。
     *
     * 状态一并置为 DELETED（由调用方传入枚举名，不写死在 SQL 里）：
     *   否则库里会留下"已逻辑删除但状态还是 READY"的行，
     *   第 8 周做索引重建比对时，这些行会被当成"应该存在于 ES 的文档"。
     */
    int softDeleteByKbId(
            @Param("kbId") Long kbId,
            @Param("deletedStatus") String deletedStatus,
            @Param("updatedAt") LocalDateTime updatedAt);

    /**
     * 索引版本号 +1，返回影响行数（第 8 周新增）。
     *
     * 为什么用 "doc_version = doc_version + 1" 而不是"先查出旧值再加一写回"：
     *   后者是读-改-写，两个并发的重建请求会读到同一个旧值，都写回 v+1，
     *   结果两批索引带着同一个版本号——版本号就失去了"区分先后"的能力。
     *   在 SQL 里做自增，MySQL 的行锁保证两次 +1 串行，得到的版本号必然不同。
     *
     * 为什么要把 updated_at 一起更新：
     *   手写 SQL 不经过 MetaObjectHandler（见接口注释）。
     *   而且"版本变了"本身就是一次有意义的修改，updated_at 应该反映它。
     *
     * 不做软删除过滤之外的额外校验：调用方（ReindexService）已经确认过文档存在且可访问。
     */
    int bumpDocVersion(@Param("id") Long id, @Param("updatedAt") LocalDateTime updatedAt);
}

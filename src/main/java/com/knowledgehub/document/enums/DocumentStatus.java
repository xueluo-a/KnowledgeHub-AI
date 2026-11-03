package com.knowledgehub.document.enums;

import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 文档处理状态机。
 *
 * 状态机放在枚举里而不是写在 Service 的 if-else 里，解决三个问题：
 *   1) 合法迁移只有一份定义。散在 Service 里时，"能不能从 READY 回到 QUEUED"
 *      这种问题要在几个方法里分别找答案，改一处忘一处就成了数据不一致。
 *   2) 非法迁移可以统一抛 409，不需要每个调用点自己判断。
 *   3) 终端状态（DELETED）能被程序识别，将来做"清理僵尸任务"时可直接筛出来。
 *
 * 迁移图（→ 表示允许）：
 *   UPLOADED   → QUEUED, FAILED, DELETING
 *   QUEUED     → PROCESSING, FAILED, DELETING
 *   PROCESSING → INDEXING, FAILED, DELETING
 *   INDEXING   → READY, FAILED, DELETING
 *   READY      → QUEUED, INDEXING, DELETING  （QUEUED 是第 8 周的"重建索引"入口）
 *   FAILED     → QUEUED, DELETING        （重试）
 *   DELETING   → DELETED
 *   DELETED    → （终态，不可再变）
 *
 * 为什么每个非终态都能直接到 DELETING：
 *   用户随时可能删掉一个正在处理的文档。若不支持，就得先等它跑完才能删，
 *   而解析大文件可能几十秒——删除按钮点不动的体验是不可接受的。
 *   代价是删除与处理任务会竞争，第 5 周靠"任务执行前检查文档状态"来处理
 *   （worker 拿到任务先看文档是否已是 DELETING，是则直接放弃）。
 *
 * 第 8 周为什么给 READY 加了 → QUEUED：
 *   第 3 周这里只有 READY → INDEXING，语义是"内容不变，只重建索引"。
 *   但真正可用的重建必须重新走一遍"读原件 → 解析 → 切分 → 索引"——
 *   切分策略变了、Embedding 模型换了，光重写索引是重建不出新结果的。
 *   而重新处理只能从 QUEUED 进入，所以必须补这条边。
 *   READY → INDEXING 保留给"仅重写索引、不重新解析"的轻量路径（本周未实现）。
 *
 *   补这条边的代价要明确：状态机多一条边 = 多一种"READY 会变回 QUEUED"的可能，
 *   前端看到已就绪的文档回到处理中不再是异常，而是用户自己点了重建。
 *   因此重建接口必须是显式的、有权限校验的、并且返回"已受理多少篇"，
 *   而不是某个后台定时行为——否则用户会以为系统在乱改状态。
 *
 * 为什么 READY 不能回到 QUEUED 这条限制在第 5、6、7 周成立、第 8 周要放宽：
 *   前三周没有"用户主动重建"这个动作，QUEUED 只可能来自上传或重试；
 *   第 8 周把它变成用户可主动触发的动作后，原有限制反而成了功能缺陷。
 */
public enum DocumentStatus {

    /** 元数据已建立，文件等待入队（第 4 周上传完成后置此状态） */
    UPLOADED,

    /** 已入队，等待 worker 领取（第 5 周 MQ 生产者置此状态） */
    QUEUED,

    /** worker 已领取，正在解析与切分（第 5、6 周） */
    PROCESSING,

    /** 切分完成，正在写入 ES（第 7、8 周） */
    INDEXING,

    /** 索引完成，可被检索 */
    READY,

    /** 处理失败，error_code / error_message 记录原因，可重试 */
    FAILED,

    /** 正在删除（第 8 周起为异步清理的中间态） */
    DELETING,

    /** 已删除，终态 */
    DELETED;

    private static final Map<DocumentStatus, Set<DocumentStatus>> ALLOWED_TRANSITIONS;

    static {
        Map<DocumentStatus, Set<DocumentStatus>> transitions = new EnumMap<>(DocumentStatus.class);
        transitions.put(UPLOADED, EnumSet.of(QUEUED, FAILED, DELETING));
        transitions.put(QUEUED, EnumSet.of(PROCESSING, FAILED, DELETING));
        transitions.put(PROCESSING, EnumSet.of(INDEXING, FAILED, DELETING));
        transitions.put(INDEXING, EnumSet.of(READY, FAILED, DELETING));
        transitions.put(READY, EnumSet.of(QUEUED, INDEXING, DELETING));
        transitions.put(FAILED, EnumSet.of(QUEUED, DELETING));
        transitions.put(DELETING, EnumSet.of(DELETED));
        transitions.put(DELETED, EnumSet.noneOf(DocumentStatus.class));
        ALLOWED_TRANSITIONS = Collections.unmodifiableMap(transitions);
    }

    /**
     * 从当前状态是否可以迁移到 target。
     */
    public boolean canTransitTo(DocumentStatus target) {
        if (target == null) {
            return false;
        }
        return ALLOWED_TRANSITIONS.get(this).contains(target);
    }

    /**
     * 是否为终态（不再接受任何迁移）。
     */
    public boolean isTerminal() {
        return ALLOWED_TRANSITIONS.get(this).isEmpty();
    }

    /**
     * 从数据库里的字符串转枚举。
     *
     * 库里出现未知值说明数据被绕过应用层写坏了（手工 SQL、错误的迁移脚本），
     * 属于系统内部错误：对外只说"服务器内部错误"，真实值只进日志。
     * 绝不能把未知值原样返回给客户端——那等于把内部状态泄漏出去。
     */
    public static DocumentStatus parse(String value) {
        if (value != null) {
            for (DocumentStatus status : values()) {
                if (status.name().equals(value)) {
                    return status;
                }
            }
        }
        throw new BusinessException(
                ErrorCode.INTERNAL_ERROR,
                "unknown document status in database: " + value);
    }
}

package com.knowledgehub.knowledge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.knowledgehub.knowledge.dto.KbMemberRow;
import com.knowledgehub.knowledge.entity.KbMember;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * kb_members 表数据访问。
 *
 * 除了标准 CRUD，额外加一个"带知识库存活校验"的角色查询，原因见方法注释。
 */
@Mapper
public interface KbMemberMapper extends BaseMapper<KbMember> {

    /**
     * 查询用户在某知识库内的角色，要求该知识库存在且未被软删除；查不到返回 null。
     *
     * 为什么要 JOIN knowledge_bases 而不是先查 kb_members 再查 knowledge_bases：
     *   1) 一次往返变两次，而且两次之间知识库可能被删，读到的状态是自相矛盾的；
     *   2) 知识库被软删除后，kb_members 里的成员行并不会消失（软删除不触发外键级联），
     *      只查成员表会认为"这个人还是成员"，于是刚删掉的库里的文档依然能访问——
     *      这是软删除最容易漏的一个越权点。
     *
     * 为什么返回 String 而不是 KbMember：
     *   调用方只要角色值。返回整个实体等于把"原来还能拿到 createdAt"之类的能力
     *   暴露给调用方，让它有机会写出依赖内部字段的代码。
     *
     * SQL 见 resources/mapper/knowledge/KbMemberMapper.xml。
     */
    String selectRoleInAliveKb(@Param("kbId") Long kbId, @Param("userId") Long userId);

    /**
     * 查询用户有权访问的全部知识库 id（第 7 周检索用）。
     *
     * 为什么单独一个"列表"方法，而不是先查出全部成员行再在 Java 里过滤：
     *   检索是高频路径（每次提问都要走），成员行可能包含已删除知识库的残留，
     *   让数据库只返回"存活知识库的 id"比拉回来一堆再筛更省也更容易保证正确。
     *
     * 为什么同样要 JOIN knowledge_bases 并要求 deleted = 0：
     *   与 selectRoleInAliveKb 同理——软删除不级联删成员行，
     *   少了这个条件，被删知识库里的 chunk 会继续出现在检索结果里，是直接的内容越权。
     *
     * 为什么返回 List<Long> 而不是 List<KbMember>：
     *   调用方只需要 id 集合，用来拼 ES 的 terms filter。返回实体等于把
     *   "原来还能读到角色/创建时间"暴露给检索模块，而检索不该关心这些。
     */
    List<Long> selectAccessibleKbIds(@Param("userId") Long userId);

    /**
     * 列出某知识库的全部成员，附带用户的名字信息（成员管理页用）。
     *
     * 为什么要 JOIN users 而不是先查成员再逐个查用户：
     *   成员列表是一屏要展示的完整表格，逐个查用户就是 N+1 次往返；
     *   而成员数天然很小（几十人量级），一次 JOIN 完全够用。
     *
     * 为什么同样要求 kb.deleted = 0：
     *   与上面两个方法同一条防线。虽然调用方会先过 KbAccessGuard，
     *   但 SQL 自己也保证"被删的库查不出成员"，避免将来有人绕过 Guard 直接调 Mapper。
     */
    List<KbMemberRow> selectMembersWithUser(@Param("kbId") Long kbId);

    /**
     * 锁定某知识库的 OWNER 成员行，用于"不能把最后一个 OWNER 移除或降级"的判断。
     *
     * 为什么必须 FOR UPDATE：
     *   "数一下还有几个 OWNER"和"删掉这一行"是两个步骤。不加锁时，
     *   两个 OWNER 同时点"退出"会各自读到"还有一个别人"、各自删除成功，
     *   库里于是变成 0 个 OWNER——这个库从此没人能改设置、没人能删，
     *   只能去数据库里手工补一行。
     *
     * 为什么锁的是"该库全部 OWNER 行"而不是"除目标外的 OWNER 行"：
     *   锁集合固定，所有并发调用拿到的是同一批行锁，不会出现
     *   "A 锁 B、B 锁 A"的交叉等待。成员数很小，多锁几行没有代价。
     */
    List<KbMember> selectOwnersForUpdate(@Param("kbId") Long kbId);
}

package com.knowledgehub.document.task.handler;

import com.knowledgehub.document.task.dto.DocumentTaskContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 占位处理器：第 5 周让"上传 → 入队 → 消费 → 成功"这条链路端到端跑通，
 * 但不做任何真实处理。
 *
 * 为什么需要一个占位实现而不是留空：
 *   没有处理器，消费者领取任务后没有"处理动作"可调用，任务会永远停在 PROCESSING。
 *   占位实现让调度框架的每一条路径（成功、重试、死信）都能在真实代码里被触发和验证。
 *
 * 第 6 周引入解析切分时，替换成 ParsingDocumentTaskHandler（解析 + 落 chunk），
 * 届时删除本类或给它加 @ConditionalOnMissingBean 让位。现在先让它存在，
 * 注释里写清楚生命周期即可。
 */
@Component
public class NoopDocumentTaskHandler implements DocumentTaskHandler {

    private static final Logger log = LoggerFactory.getLogger(NoopDocumentTaskHandler.class);

    @Override
    public void handle(DocumentTaskContext context) {
        log.info("noop document task handler invoked (parsing lands in week 6): taskId={}, documentId={}",
                context.taskId(), context.documentId());
    }
}

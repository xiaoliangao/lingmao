package com.lingmao.scm.module.robot.service.impl;

import com.lingmao.scm.common.dingtalk.DingTalkInbound;
import com.lingmao.scm.common.exception.BizException;
import com.lingmao.scm.module.robot.dto.PendingDoc;
import com.lingmao.scm.module.system.service.DingTalkSelfBindService;
import com.lingmao.scm.security.JwtAuthFilter;
import com.lingmao.scm.security.LoginUser;
import com.lingmao.scm.security.RunAs;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 机器人收到私聊（RFC 035 §3.1–§3.4）：认人、认命令，审单以本人身份做，别的话交给智能助手。
 * <p>
 * 只认单聊；发消息的人看钉钉推来的 senderStaffId（不是他自己填的），要本人确认绑定过（CONFIRMED）才认；
 * 没绑的只能发 6 位数字绑定。回执里只有单据种类、单号和原因，不写任何内部编号
 */
@Slf4j
@Component
@RequiredArgsConstructor
class RobotInbound implements DingTalkInbound {

    /** 「待审」最多列几张 */
    static final int LIST_LIMIT = 20;

    static final String UNBOUND = "还没绑定系统账号：在系统里点左下角自己的名字 › **绑定钉钉**，把显示的 6 位数字发给我。";
    static final String ALREADY_BOUND = "你已经绑好了。要换系统账号，先回「解绑」，再把新账号的数字发给我。";
    static final String NO_ASSISTANT = "没有用智能助手的权限，找管理员开。";
    private static final String NEED_LIST = "先回「待审」重新看，再按编号审。上一份清单可能没发到或已过期。";
    static final String HELP = """
            **能做的**

            - 回「待审」：列出等你审的单（需求订单、采购单、生产单、变更单）
            - 回「通过 1 3」「全部通过」：审上面列出来的
            - 回「驳回 2 原因」：驳回第 2 张
            - 直接问数据，比如「这周要交的订单」「哪些采购单还没到料」
            - 回「新对话」换个话题，回「解绑」解除绑定

            出入库、盘点、资料包、供应商准入到系统里审。""";

    private final DingTalkSelfBindService selfBind;
    private final RunAs runAs;
    private final RobotAudits audits;
    private final RobotSessions sessions;
    private final AssistantRelay assistant;
    private final RobotReply reply;

    @Override
    public void onBotMessage(JsonNode m) {
        String webhook = m.path("sessionWebhook").asString("");
        if (!"1".equals(m.path("conversationType").asString(""))) {
            reply.text(webhook, "我只在私聊里用：点我的头像，发消息给我。");
            return;
        }
        String staffId = m.path("senderStaffId").asString("");
        if (staffId.isEmpty()) {
            reply.text(webhook, "只给本公司钉钉里的人用。");
            return;
        }
        String text = text(m);
        if (text == null || text.isBlank()) {
            reply.text(webhook, "发文字就行（语音也可以）。");
            return;
        }
        RobotCommand cmd = RobotCommand.parse(text);
        Long userId = selfBind.confirmedUser(staffId);
        if (cmd.kind() == RobotCommand.Kind.BIND) {
            if (userId != null) {
                // 绑好了的人发 6 位数字不当绑定：不白耗试的次数，也不会被人骗着发别人的数字、换到别人的账号上
                reply.text(webhook, ALREADY_BOUND);
                return;
            }
            try {
                reply.text(webhook, selfBind.confirm(staffId, m.path("senderNick").asString(""), cmd.text()));
            } catch (BizException e) {
                reply.text(webhook, e.getMessage());
            }
            return;
        }
        if (userId == null) {
            reply.text(webhook, UNBOUND);
            return;
        }
        try {
            String answer = handle(userId, staffId, webhook, cmd);
            if (answer != null) {
                reply.text(webhook, answer);
            }
        } catch (RunAs.Denied e) {
            reply.text(webhook, e.getMessage());
        } catch (RuntimeException e) {
            log.warn("dingtalk_robot_command_failed", e);
            reply.text(webhook, "没办成，稍后再试。");
        }
    }

    @Override
    public void onBusy(JsonNode m) {
        reply.text(m.path("sessionWebhook").asString(""), "现在问的人多，过一分钟再发一次。");
    }

    /** 回给他的话；待审清单和问数自己回，返回 null */
    String handle(long userId, String staffId, String webhook, RobotCommand cmd) {
        return switch (cmd.kind()) {
            case HELP -> HELP;
            case UNBIND -> selfBind.unbindStaff(staffId)
                    ? "解绑了。要再用，在系统里点自己的名字 › 绑定钉钉。" : "现在没有绑定。";
            case NEW_CHAT -> {
                sessions.resetConversation(userId);
                yield "好，换个话题问吧。";
            }
            case PENDING, APPROVE, APPROVE_ALL, REJECT -> locked(userId, () -> runAs.call(userId, () -> audit(userId, webhook, cmd)));
            case ASK -> {
                // 先看账号能不能用（停用、要改初始密码）、有没有用助手的权限（网页换助手令牌的接口要它），不能就别去换令牌、投卡片
                if (!runAs.call(userId, () -> LoginUser.hasAuthority(JwtAuthFilter.ASSISTANT_PERM))) {
                    yield NO_ASSISTANT;
                }
                assistant.ask(userId, staffId, webhook, cmd.text());
                yield null;
            }
            case BIND -> throw new IllegalStateException("绑定在上面处理");
        };
    }

    private String audit(long userId, String webhook, RobotCommand cmd) {
        return switch (cmd.kind()) {
            case PENDING -> {
                list(userId, webhook);
                yield null;
            }
            case APPROVE -> approve(userId, cmd.numbers(), false);
            case APPROVE_ALL -> approve(userId, List.of(), true);
            case REJECT -> reject(userId, cmd.numbers(), cmd.text());
            default -> throw new IllegalStateException(cmd.kind().name());
        };
    }

    private void list(long userId, String webhook) {
        RobotAudits.Listing listing = audits.pending(LIST_LIMIT);
        if (reply.tryText(webhook, listingText(listing))) {
            sessions.savePending(userId, listing.docs());
        } else {
            sessions.clearPending(userId);
        }
    }

    private static String listingText(RobotAudits.Listing listing) {
        if (listing.docs().isEmpty()) {
            return "现在没有等你审的单。";
        }
        StringBuilder b = new StringBuilder("**等你审的 ").append(listing.total()).append(" 张**\n\n");
        int i = 1;
        for (PendingDoc d : listing.docs()) {
            b.append(i++).append(". ").append(d.title());
            if (!d.summary().isEmpty()) {
                b.append(" · ").append(d.summary());
            }
            b.append('\n');
        }
        if (listing.total() > listing.docs().size()) {
            b.append("\n还有 ").append(listing.total() - listing.docs().size()).append(" 张，先审这些，或者到系统里看。\n");
        }
        return b.append("\n回「通过 1 3」「全部通过」，或「驳回 2 原因」。").toString();
    }

    private String approve(long userId, List<Integer> numbers, boolean all) {
        List<PendingDoc> listed = sessions.pending(userId);
        if (listed == null) {
            return NEED_LIST;
        }
        if (!all && numbers.isEmpty()) {
            return "审哪几张？回「通过 1 3」，或者「全部通过」。";
        }
        List<String> missing = new ArrayList<>();
        List<PendingDoc> picked = new ArrayList<>();
        if (all) {
            listed.stream().filter(d -> !sessions.isDone(userId, d)).forEach(picked::add);
        } else {
            for (int n : numbers) {
                if (n < 1 || n > listed.size()) {
                    missing.add(String.valueOf(n));
                } else {
                    picked.add(listed.get(n - 1));
                }
            }
        }
        if (picked.isEmpty()) {
            return missing.isEmpty() ? "列出来的都处理过了，回「待审」重新看。"
                    : "清单里没有第 " + String.join("、", missing) + " 张，回「待审」重新看。";
        }
        List<String> ok = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (PendingDoc d : picked) {
            if (sessions.isDone(userId, d)) {
                failed.add(d.title() + "：刚才已经处理过了");
                continue;
            }
            RobotAudits.Outcome o = audits.approve(d);
            if (o.ok()) {
                sessions.markDone(userId, d);
                ok.add(d.title() + (o.note() == null ? "" : "（" + o.note() + "）"));
            } else {
                failed.add(d.title() + "：" + o.note());
            }
        }
        missing.forEach(n -> failed.add("第 " + n + " 张：清单里没有"));
        return summary("通过了", ok, failed);
    }

    private String reject(long userId, List<Integer> numbers, String reason) {
        if (numbers.isEmpty()) {
            return "驳回哪一张？回「驳回 编号 原因」，比如「驳回 2 数量不对」。";
        }
        if (reason == null || reason.isBlank()) {
            return "驳回要写原因：比如「驳回 " + numbers.getFirst() + " 数量不对」。";
        }
        if (reason.length() > 255) {
            return "原因最多 255 个字。";
        }
        List<PendingDoc> listed = sessions.pending(userId);
        if (listed == null) {
            return NEED_LIST;
        }
        int n = numbers.getFirst();
        if (n < 1 || n > listed.size()) {
            return "清单里没有第 " + n + " 张，回「待审」重新看。";
        }
        PendingDoc d = listed.get(n - 1);
        if (sessions.isDone(userId, d)) {
            return d.title() + " 刚才已经处理过了。";
        }
        RobotAudits.Outcome o = audits.reject(d, reason.strip());
        if (!o.ok()) {
            return "没驳回 " + d.title() + "：" + o.note();
        }
        sessions.markDone(userId, d);
        return "驳回了 " + d.title() + "，已告诉提交的人。";
    }

    private static String summary(String verb, List<String> ok, List<String> failed) {
        StringBuilder b = new StringBuilder();
        if (!ok.isEmpty()) {
            b.append("**").append(verb).append(" ").append(ok.size()).append(" 张**\n\n");
            ok.forEach(t -> b.append("- ").append(t).append('\n'));
        }
        if (!failed.isEmpty()) {
            if (!b.isEmpty()) {
                b.append('\n');
            }
            b.append("**没成 ").append(failed.size()).append(" 张**\n\n");
            failed.forEach(t -> b.append("- ").append(t).append('\n'));
        }
        return b.toString().strip();
    }

    /** 同一个人的审单命令一条一条做；等太久（上一条还在审一大批）就说一声 */
    private String locked(long userId, java.util.function.Supplier<String> work) {
        ReentrantLock lock = sessions.lock(userId);
        try {
            if (!lock.tryLock(30, TimeUnit.SECONDS)) {
                return "上一条还在处理，等它回了再发。";
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "被打断了，再发一次。";
        }
        try {
            return work.get();
        } finally {
            lock.unlock();
        }
    }

    /** 文字消息取 text.content，语音取钉钉转好的文字；别的类型是 null */
    static String text(JsonNode m) {
        String type = m.path("msgtype").asString("");
        if ("text".equals(type)) {
            return m.path("text").path("content").asString("");
        }
        if ("audio".equals(type)) {
            return m.path("content").path("recognition").asString("");
        }
        return null;
    }
}

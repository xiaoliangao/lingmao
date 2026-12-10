package com.lingmao.scm.module.robot.service.impl;

import com.lingmao.scm.module.robot.service.impl.RobotCommand.Kind;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 钉钉里回的几个字怎么认（RFC 035 §3.3）：只认整句，别的交给助手 */
class RobotCommandTest {

    /** 规则：编号空格、逗号（全角也行）、顿号、范围都认，去重 */
    @Test
    void approveNumbers() {
        assertThat(RobotCommand.parse("通过 1 3")).isEqualTo(new RobotCommand(Kind.APPROVE, List.of(1, 3), null));
        assertThat(RobotCommand.parse("同意１，３、５").numbers()).containsExactly(1, 3, 5);
        assertThat(RobotCommand.parse("过 2-4").numbers()).containsExactly(2, 3, 4);
        assertThat(RobotCommand.parse("1 3 通过").numbers()).containsExactly(1, 3);
        assertThat(RobotCommand.parse("通过 3 3 1").numbers()).containsExactly(3, 1);
        assertThat(RobotCommand.parse("通过").kind()).isEqualTo(Kind.APPROVE);
        assertThat(RobotCommand.parse("通过").numbers()).isEmpty();
        assertThat(RobotCommand.parse("全部通过。").kind()).isEqualTo(Kind.APPROVE_ALL);
        assertThat(RobotCommand.parse("都同意").kind()).isEqualTo(Kind.APPROVE_ALL);
    }

    /** 规则：驳回要带编号，后面是原因；光"驳回"两个字也算（回去问编号）；"驳回的单有哪些"是问题 */
    @Test
    void reject() {
        RobotCommand c = RobotCommand.parse("驳回 2 数量不对，要 300 件");
        assertThat(c.kind()).isEqualTo(Kind.REJECT);
        assertThat(c.numbers()).containsExactly(2);
        assertThat(c.text()).isEqualTo("数量不对,要 300 件");
        assertThat(RobotCommand.parse("退回2：价格高").text()).isEqualTo("价格高");
        assertThat(RobotCommand.parse("驳回 2").text()).isEmpty();
        assertThat(RobotCommand.parse("驳回").kind()).isEqualTo(Kind.REJECT);
        assertThat(RobotCommand.parse("驳回的单有哪些").kind()).isEqualTo(Kind.ASK);
    }

    /** 规则：6 位数字是绑定；待审、帮助、解绑、新对话认几种说法；整句里带这些词的不算 */
    @Test
    void otherCommandsAndQuestions() {
        assertThat(RobotCommand.parse(" 012345 ")).isEqualTo(new RobotCommand(Kind.BIND, List.of(), "012345"));
        // 清单外的编号留着，由回执说"清单里没有第 100 张"
        assertThat(RobotCommand.parse("通过 0 100").numbers()).containsExactly(0, 100);
        assertThat(RobotCommand.parse("绑定 123456").text()).isEqualTo("123456");
        assertThat(RobotCommand.parse("待审").kind()).isEqualTo(Kind.PENDING);
        assertThat(RobotCommand.parse("待我审核").kind()).isEqualTo(Kind.PENDING);
        assertThat(RobotCommand.parse("？").kind()).isEqualTo(Kind.HELP);
        assertThat(RobotCommand.parse("解绑").kind()).isEqualTo(Kind.UNBIND);
        assertThat(RobotCommand.parse("新对话").kind()).isEqualTo(Kind.NEW_CHAT);
        assertThat(RobotCommand.parse("审核过的采购单有哪些").kind()).isEqualTo(Kind.ASK);
        assertThat(RobotCommand.parse("通过率是多少").kind()).isEqualTo(Kind.ASK);
        assertThat(RobotCommand.parse("1234567").kind()).isEqualTo(Kind.ASK);
        assertThat(RobotCommand.parse("这周要交的订单").text()).isEqualTo("这周要交的订单");
    }
}
